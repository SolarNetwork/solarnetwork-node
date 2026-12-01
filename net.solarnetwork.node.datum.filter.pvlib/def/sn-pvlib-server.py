"""A local HTTP server for SolarNode's pvlib calculations.

    python sn-pvlib-server.py [--host HOST] [--port PORT] [--idle-timeout SECONDS]

Serves the calculations in sn_pvlib.py, beside this script, so SolarNode can
call them without starting Python for each one:

- POST /ghi-to-poa: the POA irradiance of a PV array from a GHI reading. The
  request body is a JSON object of ghi-to-poa.py's options, by their long names
  without the leading --, and the response is the JSON object ghi-to-poa.py
  prints (see sn_pvlib.ghi_to_poa() for the differences).
- POST /pv-expected-power: the expected power of a PV array, likewise with the
  options of pv-expected-power.py and the JSON object it prints.
- GET /health: the server's status, its Python and library versions, uptime,
  and request and error counts.

Option values can be JSON numbers, booleans or strings, and null is the same as
leaving the option out. An invalid request returns status 400 and a JSON object
whose `error` is the message, the same one pv-expected-power.py prints for the
same options. Anything unexpected returns 500, and is logged with its traceback.

It listens on 127.0.0.1 port 8099, so only programs on the same computer can
call it, unless given another IP address with --host, such as 0.0.0.0 for every
IPv4 address, or another port with --port. The server has no authentication,
so when it listens on any address but a loopback one, it logs a warning that
anyone who can connect can use it.

Connections are kept alive, and each is served by its own thread, but the
calculations run one at a time. Started by systemd socket activation, the server
uses the socket systemd passes, and --host and --port are not used. It exits
after --idle-timeout seconds without an open connection, and under socket
activation systemd starts it again for the next one.
"""

import argparse
import ipaddress
import json
import logging
import os
import platform
import socket
import sys
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from importlib import metadata

import sn_pvlib

DEFAULT_HOST = '127.0.0.1'
DEFAULT_PORT = 8099
DEFAULT_IDLE_TIMEOUT = 1800

# the largest request body accepted, in bytes
MAX_BODY = 64 * 1024

# seconds a connection can wait for its client, such as between kept-alive
# requests, before it is closed: longer than the minute between a node's usual
# samples, so a client sampling every minute keeps its connection, rather than
# sending its next request just as the server closes it
CONNECTION_TIMEOUT = 90

# the first file descriptor of the sockets systemd passes (SD_LISTEN_FDS_START)
SYSTEMD_FIRST_FD = 3

log = logging.getLogger('sn-pvlib-server')


class Calculation:
    """A calculation endpoint: a sn_pvlib function, with the parser of its options."""

    def __init__(self, path: str, function, parser: argparse.ArgumentParser):
        self.path = path
        self.function = function
        self.parser = parser
        # the parser's long option names, without the leading --; --help is
        # not an option here, as it prints the help and exits
        self.options = {s[2:] for a in parser._actions for s in a.option_strings
                        if s.startswith('--') and s != '--help'}

    def arguments(self, options) -> list:
        """Command arguments from a JSON object of options."""
        if not isinstance(options, dict):
            raise sn_pvlib.InputError('the request body must be a JSON object of options')
        args = []
        for name, value in options.items():
            if name not in self.options:
                raise sn_pvlib.InputError("unknown option '%s'" % name)
            if value is None:
                continue
            if isinstance(value, bool):
                value = 'true' if value else 'false'
            elif isinstance(value, (int, float)):
                value = str(value)
            elif not isinstance(value, str):
                raise sn_pvlib.InputError('--%s: value must be a number, boolean or string'
                                          % name)
            # one argument with =, so a value starting with - is not an option
            args.append('--%s=%s' % (name, value))
        return args

    def run(self, args: list) -> dict:
        return self.function(**sn_pvlib.parse(self.parser, args))


CALCULATIONS = {c.path: c for c in (
    Calculation('/ghi-to-poa', sn_pvlib.ghi_to_poa, sn_pvlib.ghi_to_poa_parser()),
    Calculation('/pv-expected-power', sn_pvlib.expected_power,
                sn_pvlib.expected_power_parser()),
)}
HEALTH = '/health'

# the most of a request body to log with an unexpected error, in characters
MAX_LOGGED_BODY = 2000


def versions() -> dict:
    """The versions of Python and the libraries the calculations use."""
    result = {'python': platform.python_version()}
    for name in ('pvlib', 'pandas', 'numpy', 'scipy'):
        try:
            result[name] = metadata.version(name)
        except metadata.PackageNotFoundError:
            result[name] = None
    return result


class IdleTimeout(Exception):
    """Raised to stop the server once it has been idle long enough."""


class Server(ThreadingHTTPServer):
    """An HTTP server with a thread per connection, one calculation at a time,
    and an exit when idle."""

    # handler threads do not keep the process alive, and are not waited for when
    # the server closes, so an idle kept-alive connection does not delay an exit
    daemon_threads = True
    block_on_close = False

    def __init__(self, host: str, port: int, sock: socket.socket = None,
                 idle_timeout: float = 0):
        if sock is None and ipaddress.ip_address(host).version == 6:
            self.address_family = socket.AF_INET6
        super().__init__((host, port), Handler, bind_and_activate=sock is None)
        if sock is not None:
            self.socket.close()
            self.socket = sock
            self.server_address = sock.getsockname()
        self.idle_timeout = idle_timeout
        self.versions = versions()
        self.started = time.monotonic()
        # guards the counts below
        self.state = threading.Lock()
        self.connections = 0
        self.last_closed = self.started
        self.requests = 0
        self.errors = 0
        # the calculations, one at a time: with the GIL they would not run
        # faster in parallel, and this way nothing relies on pandas or pvlib
        # being thread safe
        self.calculation = threading.Lock()

    def process_request(self, request, client_address):
        # called by serve_forever() for each new connection, before its thread
        # starts, so a connection always counts before the idle check sees it
        with self.state:
            self.connections += 1
        super().process_request(request, client_address)

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            with self.state:
                self.connections -= 1
                self.last_closed = time.monotonic()

    def service_actions(self):
        # called by serve_forever() between connections, about every 0.5 s
        if self.idle_timeout > 0:
            with self.state:
                idle = not self.connections and (
                    time.monotonic() - self.last_closed >= self.idle_timeout)
            if idle:
                raise IdleTimeout()

    def calculate(self, calculation: Calculation, body: bytes):
        """The (status, JSON object) response to a calculation request."""
        try:
            try:
                options = json.loads(body)
            except ValueError as e:
                raise sn_pvlib.InputError('invalid JSON: %s' % e)
            args = calculation.arguments(options)
            with self.calculation:
                status, response = HTTPStatus.OK, calculation.run(args)
        except sn_pvlib.InputError as e:
            status, response = HTTPStatus.BAD_REQUEST, {'error': str(e)}
        except Exception as e:
            log.exception('%s failed for %s', calculation.path,
                          body.decode(errors='replace')[:MAX_LOGGED_BODY])
            status, response = (HTTPStatus.INTERNAL_SERVER_ERROR,
                                {'error': '%s: %s' % (type(e).__name__, e)})
        self.count(status)
        return status, response

    def handle_error(self, request, client_address):
        # an exception outside a calculation, which socketserver would print
        # with its traceback: a client closing its connection early is not the
        # server's error, so log that on one line
        e = sys.exc_info()[1]
        if isinstance(e, OSError):
            log.warning('connection from %s failed: %s', client_address, e)
        else:
            log.exception('request from %s failed', client_address)

    def count(self, status: int):
        with self.state:
            self.requests += 1
            if status >= 400:
                self.errors += 1

    def health(self) -> dict:
        with self.state:
            return {'status': 'ok',
                    **self.versions,
                    'uptime': round(time.monotonic() - self.started, 3),
                    'requests': self.requests,
                    'errors': self.errors}


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    server_version = 'sn-pvlib-server'
    timeout = CONNECTION_TIMEOUT
    # http.server writes the headers and the body separately; without
    # TCP_NODELAY the body waits for the client to acknowledge the headers,
    # which a client delays by about 40 ms on a kept-alive connection
    disable_nagle_algorithm = True

    def log_message(self, format, *args):
        # no log for each request, nor for http.server's own errors, which go
        # to the client
        pass

    def reply(self, status: int, obj: dict, close=False, allow=None):
        body = (json.dumps(obj) + '\n').encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        if allow:
            self.send_header('Allow', allow)
        if close:
            # the request was not read in full, so the connection cannot be reused
            self.send_header('Connection', 'close')
            self.close_connection = True
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(body)

    def send_error(self, code, message=None, explain=None):
        # http.server's own errors, such as for a malformed request or an
        # unsupported method, as JSON
        self.reply(code, {'error': message or HTTPStatus(code).phrase}, close=True)

    def do_GET(self):
        if self.path == HEALTH:
            self.reply(HTTPStatus.OK, self.server.health())
        elif self.path in CALCULATIONS:
            self.reply(HTTPStatus.METHOD_NOT_ALLOWED, {'error': 'use POST'}, allow='POST')
        else:
            self.reply(HTTPStatus.NOT_FOUND, {'error': 'not found'})

    def do_POST(self):
        body = self.read_body()
        if body is None:
            return
        calculation = CALCULATIONS.get(self.path)
        if calculation is not None:
            self.reply(*self.server.calculate(calculation, body))
        elif self.path == HEALTH:
            self.reply(HTTPStatus.METHOD_NOT_ALLOWED, {'error': 'use GET'}, allow='GET')
        else:
            self.reply(HTTPStatus.NOT_FOUND, {'error': 'not found'})

    def read_body(self):
        """The request body, or None after replying with an error.

        The body is read even for a request that fails, so the connection can
        be reused, unless it has no length or is too large: then the reply
        closes the connection.
        """
        length = self.headers.get('Content-Length')
        if length is None:
            self.reply(HTTPStatus.LENGTH_REQUIRED, {'error': 'Content-Length required'},
                       close=True)
            return None
        try:
            length = int(length)
            if length < 0:
                raise ValueError()
        except ValueError:
            self.reply(HTTPStatus.BAD_REQUEST, {'error': 'invalid Content-Length'}, close=True)
            return None
        if length > MAX_BODY:
            self.reply(HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                       {'error': 'request body over %d bytes' % MAX_BODY}, close=True)
            return None
        return self.rfile.read(length)


def systemd_socket():
    """The listening socket systemd passes with socket activation, or None."""
    if os.environ.get('LISTEN_PID') != str(os.getpid()):
        return None
    count = int(os.environ.get('LISTEN_FDS', '0'))
    # as sd_listen_fds(), so a child process does not take the sockets as its own
    for name in ('LISTEN_PID', 'LISTEN_FDS', 'LISTEN_FDNAMES'):
        os.environ.pop(name, None)
    if count < 1:
        return None
    if count > 1:
        log.warning('serving the first of the %d sockets systemd passed', count)
    return socket.socket(fileno=SYSTEMD_FIRST_FD)


def ip_address(value: str) -> str:
    """The --host value: an IP address, not a host name, which can resolve to more
    than one address, such as localhost to both 127.0.0.1 and ::1."""
    try:
        return str(ipaddress.ip_address(value))
    except ValueError:
        raise argparse.ArgumentTypeError("invalid IP address: '%s'" % value)


def port_number(value: str) -> int:
    """The --port value: 0 to 65535."""
    try:
        port = int(value)
    except ValueError:
        port = -1
    if not 0 <= port <= 65535:
        raise argparse.ArgumentTypeError("invalid port: '%s'" % value)
    return port


def address_text(address: tuple) -> str:
    """An IP socket address as host:port, with an IPv6 host in brackets."""
    host, port = address[:2]
    return ('[%s]:%d' if ':' in host else '%s:%d') % (host, port)


def log_listening(server: Server, systemd: bool):
    """Log the address the server listens on and the versions it calculates with,
    with a warning when other computers can connect to it."""
    address = server.server_address
    log.info('listening on %s%s; %s', address_text(address),
             ' (systemd socket)' if systemd else '',
             ', '.join('%s %s' % (k, v) for k, v in server.versions.items()))
    if not ipaddress.ip_address(address[0]).is_loopback:
        log.warning('%s is not a loopback address, and the server has no authentication: '
                    'anyone who can connect to it can use the server', address_text(address))


def main(argv=None):
    p = argparse.ArgumentParser(
        description='Serve the pvlib POA irradiance and expected power calculations over '
                    'HTTP.')
    p.add_argument('--host', type=ip_address, default=DEFAULT_HOST,
                   help='IP address to listen on, such as 0.0.0.0 for every IPv4 address, '
                        'unless started by systemd socket activation (default %(default)s)')
    p.add_argument('--port', type=port_number, default=DEFAULT_PORT,
                   help='port to listen on, or 0 for any free port, unless started by '
                        'systemd socket activation (default %(default)s)')
    p.add_argument('--idle-timeout', type=float, default=DEFAULT_IDLE_TIMEOUT,
                   help='seconds without an open connection after which to exit, or 0 to '
                        'never exit (default %(default)s)')
    args = p.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format='%(levelname)s %(message)s')

    sock = systemd_socket()
    try:
        server = Server(args.host, args.port, sock, args.idle_timeout)
    except OSError as e:
        log.error('cannot listen on %s: %s', address_text((args.host, args.port)), e)
        sys.exit(1)
    log_listening(server, sock is not None)
    try:
        server.serve_forever()
    except IdleTimeout:
        log.info('exiting after %g s without a connection', args.idle_timeout)
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == '__main__':
    main()
