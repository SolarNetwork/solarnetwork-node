"""Developer checks of the pvlib server, sn-pvlib-server.py, using unittest.

    python def/sn-pvlib-server-check.py

1. Each endpoint against its command, for the same options: /pv-expected-power
   returns the JSON object pv-expected-power.py prints, and /ghi-to-poa the keys
   and values (to a relative 1e-9) of the one ghi-to-poa.py prints. The inputs
   where /ghi-to-poa differs from ghi-to-poa.py on purpose are their own cases.
2. Errors: invalid options return 400 with the command's error message, and
   other bad requests their own status, all as JSON.
3. The server: kept-alive connections without a delayed-ACK stall, concurrent
   and slow clients, the idle exit, --host with IPv4 and IPv6 loopback
   addresses, the warning for other addresses, systemd socket activation (when
   systemd-socket-activate is installed) and steady memory (on Linux).
"""

import warnings

warnings.simplefilter('ignore')

import concurrent.futures  # noqa: E402
import http.client  # noqa: E402
import importlib.util  # noqa: E402
import json  # noqa: E402
import math  # noqa: E402
import os  # noqa: E402
import re  # noqa: E402
import shutil  # noqa: E402
import socket  # noqa: E402
import statistics  # noqa: E402
import subprocess  # noqa: E402
import sys  # noqa: E402
import threading  # noqa: E402
import time  # noqa: E402
import types  # noqa: E402
import unittest  # noqa: E402

import pandas as pd  # noqa: E402
from pvlib.location import Location  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.join(HERE, 'sn-pvlib-server.py')
EXPECTED_POWER = os.path.join(HERE, 'pv-expected-power.py')
GHI_TO_POA = os.path.join(HERE, 'ghi-to-poa.py')

# so the scripts run here do not write __pycache__ beside themselves
ENV = dict(os.environ, PYTHONDONTWRITEBYTECODE='1')

SITE = {'latitude': -36.8509, 'longitude': 174.7645, 'zone': 'Pacific/Auckland'}
LOCATION = Location(SITE['latitude'], SITE['longitude'], tz=SITE['zone'])
DAY = '2026-11-19'

# the server shared by the tests that need no server of their own
shared = None


def setUpModule():
    global shared
    shared = ServerProcess()


def tearDownModule():
    shared.stop()


def arguments(options: dict) -> list:
    """Command arguments for a JSON object of options."""
    args = []
    for k, v in options.items():
        args += ['--' + k, str(v).lower() if isinstance(v, bool) else str(v)]
    return args


def run(script: str, options: dict) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, script] + arguments(options), capture_output=True,
                          text=True, env=ENV)


def clear_sky_ghi(when: str) -> float:
    times = pd.DatetimeIndex([when], tz=SITE['zone'])
    return float(LOCATION.get_clearsky(times)['ghi'].iloc[0])


def free_port() -> int:
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def can_listen(host: str) -> bool:
    """Whether a socket can listen on host here, such as ::1 when IPv6 is enabled."""
    try:
        with socket.socket(socket.AF_INET6 if ':' in host else socket.AF_INET) as s:
            s.bind((host, 0))
        return True
    except OSError:
        return False


def load_server():
    """The server script as a module, loaded in this process."""
    spec = importlib.util.spec_from_file_location('sn_pvlib_server', SERVER)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def rss_mb(pid: int) -> float:
    with open('/proc/%d/status' % pid) as f:
        for line in f:
            if line.startswith('VmRSS:'):
                return int(line.split()[1]) / 1024


def request(conn: http.client.HTTPConnection, method: str, path: str, body=None):
    """(status, response, JSON object) for a request on a connection."""
    if isinstance(body, dict):
        body = json.dumps(body)
    conn.request(method, path, body)
    r = conn.getresponse()
    data = r.read()
    return r.status, r, json.loads(data) if data else None


def raw_request(port: int, data: bytes) -> bytes:
    """The response to raw request bytes, read until the server closes."""
    with socket.create_connection(('127.0.0.1', port), timeout=10) as s:
        s.sendall(data)
        chunks = []
        while True:
            chunk = s.recv(65536)
            if not chunk:
                return b''.join(chunks)
            chunks.append(chunk)


class ServerProcess:
    """The server in a process of its own, listening on a free port."""

    def __init__(self, *args, host='127.0.0.1'):
        # host is the address to connect to, which args can change with --host
        self.host = host
        self.process = subprocess.Popen([sys.executable, SERVER, '--port', '0', *args],
                                        stderr=subprocess.PIPE, text=True, env=ENV)
        # the first line of the log
        self.started = self.process.stderr.readline()
        m = re.search(r'listening on \S+:(\d+);', self.started)
        if m is None:
            self.stop()
            raise RuntimeError('the server did not start: %s' % self.started)
        self.port = int(m.group(1))

    def connection(self, timeout=60) -> http.client.HTTPConnection:
        return http.client.HTTPConnection(self.host, self.port, timeout=timeout)

    def stop(self) -> str:
        """Stop the server if it is running, and return the rest of its log."""
        if self.process.poll() is None:
            self.process.terminate()
        try:
            return self.process.communicate(timeout=10)[1]
        except subprocess.TimeoutExpired:
            self.process.kill()
            return self.process.communicate()[1]


class EndpointTests(unittest.TestCase):
    """Each endpoint gives its command's result."""

    def setUp(self):
        self.conn = shared.connection()

    def tearDown(self):
        self.conn.close()

    def post(self, path: str, options: dict):
        status, _, result = request(self.conn, 'POST', path, options)
        return status, result

    def assert_same(self, served: dict, expected: dict):
        """The same keys in the same order, with the same values to 1e-9."""
        self.assertEqual(list(served), list(expected))
        for k, v in expected.items():
            if isinstance(v, str):
                self.assertEqual(served[k], v, k)
            else:
                self.assertAlmostEqual(served[k], v, delta=1e-9 * max(1, abs(v)), msg=k)

    def test_expected_power_matches_command(self):
        cases = [
            {**SITE, 'date': DAY + 'T09:00', 'pdc0': 6000, 'gamma-pdc': -0.0035,
             'ac-rating': 5000, 'install-date': '2021-03-01', 'array-tilt': 15,
             'array-azimuth': 90, 'irradiance': 600, 'temp-air': 17},
            {**SITE, 'date': DAY + 'T09:00', 'pdc0': 6000, 'array-tilt': 15,
             'array-azimuth': 90, 'poa': 800, 'temp-module': 45},
            {**SITE, 'date': DAY + 'T09:00', 'pdc0': 6000, 'array-tilt': 15,
             'array-azimuth': 270, 'poa': 800, 'poa-sensor-azimuth': 90},
            {**SITE, 'date': DAY + 'T09:00', 'pdc0': 6000, 'array-tilt': 15,
             'array-azimuth': 90, 'poa': 800, 'poa-back': 95, 'bifacial': True,
             'loss-percent': 9.61, 'loss-low-light-percent': 3, 'loss-wiring-percent': 2},
            {**SITE, 'date': DAY + 'T09:00', 'pdc0': 6000, 'array-tilt': 15,
             'array-azimuth': 90, 'irradiance': 600, 'ac-rating': 5000,
             'inverter-efficiency-curve': '10=96.2,20=97.6,30=97.9,50=98.1,75=98.0,100=97.8'},
            {**SITE, 'date': DAY + 'T14:30:00+13:00', 'pdc0': 250000, 'tracking': True,
             'backtrack': True, 'gcr': 0.35, 'bifacial': True, 'bifaciality': 0.7,
             'albedo': 0.2, 'height': 2, 'pitch': 5.7, 'irradiance': 850, 'wind-speed': 3.5,
             'racking': 'open_rack_glass_glass', 'transpose': 'isotropic'},
            {**SITE, 'date': DAY + 'T23:00', 'pdc0': 6000, 'irradiance': -2.5},
        ]
        for options in cases:
            with self.subTest(options=options):
                p = run(EXPECTED_POWER, options)
                self.assertEqual((p.returncode, p.stderr), (0, ''))
                status, served = self.post('/pv-expected-power', options)
                self.assertEqual(status, 200, served)
                self.assertEqual(served, json.loads(p.stdout))

    GHI_TO_POA_ARRAYS = [
        {'array-tilt': 20, 'array-azimuth': 0},
        {'array-tilt': 2.5, 'array-azimuth': 170},
        {'array-tilt': 15, 'array-azimuth': 90, 'transpose': 'perez-driesse', 'albedo': 0.2},
        {'array-tilt': -15, 'array-azimuth': 270},
        {'array-tilt': 30, 'array-azimuth': 300, 'transpose': 'perez', 'min-cos-zenith': 0.1,
         'max-zenith': 85, 'altitude': 120},
        {'array-tilt': 35, 'array-azimuth': 45, 'transpose': 'isotropic'},
        {'tracking': True, 'axis-azimuth': 0, 'backtrack': True, 'gcr': 0.35, 'max-angle': 60},
        {'tracking': True, 'axis-tilt': 5, 'axis-azimuth': 10},
        {'array-tilt': 25, 'array-azimuth': 350, 'bifacial': True, 'bifaciality': 0.7,
         'gcr': 0.4, 'height': 1.8, 'pitch': 5, 'shade-factor': -0.05,
         'transmission-factor': -0.01},
        {'tracking': True, 'backtrack': True, 'gcr': 0.35, 'bifacial': True,
         'bifaciality': 0.7, 'albedo': 0.2, 'height': 2, 'pitch': 5.7,
         'transpose': 'perez-driesse'},
    ]

    def test_ghi_to_poa_matches_command(self):
        cases = []
        for hour in ('07:00', '12:30', '17:00', '22:00'):
            when = '%sT%s' % (DAY, hour)
            ghi = round(clear_sky_ghi(when) * 0.8, 3)
            cases += [{**SITE, 'date': when, 'irradiance': ghi, **array}
                      for array in self.GHI_TO_POA_ARRAYS]
        with concurrent.futures.ThreadPoolExecutor(os.cpu_count()) as pool:
            commands = list(pool.map(lambda options: run(GHI_TO_POA, options), cases))
        for options, p in zip(cases, commands):
            with self.subTest(options=options):
                self.assertEqual((p.returncode, p.stderr), (0, ''))
                status, served = self.post('/ghi-to-poa', options)
                self.assertEqual(status, 200, served)
                self.assert_same(served, json.loads(p.stdout))

    def test_same_poa_from_both_endpoints(self):
        # one implementation, so the POA a POA filter records is the one the
        # expected power filter uses
        for array in self.GHI_TO_POA_ARRAYS:
            options = {**SITE, 'date': DAY + 'T10:00', 'irradiance': 700, **array}
            with self.subTest(options=options):
                _, poa = self.post('/ghi-to-poa', options)
                _, power = self.post('/pv-expected-power', {**options, 'pdc0': 5000})
                for k in [k for k in poa if k.startswith('poa_')]:
                    self.assertEqual(power[k], poa[k], k)

    def test_repeated_local_time(self):
        # 02:30 happens twice when New Zealand daylight saving time ends: the
        # command fails, the server takes the standard time one
        options = {**SITE, 'date': '2026-04-05T02:30', 'irradiance': 0, 'array-tilt': 20}
        p = run(GHI_TO_POA, options)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn('Cannot infer dst time', p.stderr)
        status, served = self.post('/ghi-to-poa', options)
        self.assertEqual(status, 200, served)
        _, standard = self.post('/ghi-to-poa', {**options, 'date': '2026-04-05T02:30+12:00'})
        self.assertEqual(served['zenith'], standard['zenith'])

    def test_skipped_local_time(self):
        # 02:30 does not happen when New Zealand daylight saving time starts:
        # the command fails, the server moves it forward to 03:00
        options = {**SITE, 'date': '2026-09-27T02:30', 'irradiance': 0, 'array-tilt': 20}
        p = run(GHI_TO_POA, options)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn('nonexistent time', p.stderr)
        status, served = self.post('/ghi-to-poa', options)
        self.assertEqual(status, 200, served)
        _, moved = self.post('/ghi-to-poa', {**options, 'date': '2026-09-27T03:00+13:00'})
        self.assertEqual(served['zenith'], moved['zenith'])

    def test_negative_ghi(self):
        options = {**SITE, 'date': DAY + 'T12:30', 'irradiance': -5, 'array-tilt': 20}
        p = run(GHI_TO_POA, options)
        self.assertLess(json.loads(p.stdout)['poa_global'], 0)
        _, served = self.post('/ghi-to-poa', options)
        self.assertEqual((served['ghi'], served['poa_global']), (0, 0))

    def test_impossible_ghi_caps_dni(self):
        # far more GHI than the sun can give so low in the sky
        options = {**SITE, 'date': DAY + 'T07:00', 'irradiance': 1100, 'array-tilt': 20,
                   'array-azimuth': 90}
        p = run(GHI_TO_POA, options)
        self.assertGreater(json.loads(p.stdout)['dni'], 5000)
        _, served = self.post('/ghi-to-poa', options)
        # the extraterrestrial irradiance is at most 1415 W/m^2
        self.assertLess(served['dni'], 1415)
        self.assertGreaterEqual(served['poa_sky_diffuse'], 0)
        self.assertAlmostEqual(
            served['ghi'], served['dni'] * math.cos(math.radians(served['zenith'])) + served['dhi'],
            delta=1e-9)

    def test_negative_tilt_with_perez(self):
        # with Perez, the command gives a negative tilt another POA than the
        # same plane given with a positive tilt; the server does not
        options = {**SITE, 'date': DAY + 'T10:00', 'irradiance': 700, 'transpose': 'perez'}
        negative = {**options, 'array-tilt': -20, 'array-azimuth': 180}
        positive = {**options, 'array-tilt': 20, 'array-azimuth': 0}
        command_negative = json.loads(run(GHI_TO_POA, negative).stdout)
        command_positive = json.loads(run(GHI_TO_POA, positive).stdout)
        self.assertGreater(abs(command_negative['poa_global'] - command_positive['poa_global']), 1)
        _, served = self.post('/ghi-to-poa', negative)
        self.assert_same(served, command_positive)

    def test_rejects_what_command_calculates(self):
        options = {**SITE, 'date': DAY + 'T10:00', 'irradiance': 700, 'array-tilt': 20}
        cases = [
            ({'irradiance': 700},
             'the following arguments are required: --latitude, --longitude'),
            ({**SITE, 'array-tilt': 20},
             'the following arguments are required: --irradiance'),
            ({**options, 'irradiance': 2500},
             "--irradiance: value '2500.0' not a number up to 2000"),
            ({**options, 'latitude': 95},
             "--latitude: value '95.0' not a number between -90 and 90"),
            ({**options, 'array-tilt': 95},
             "--array-tilt: value '95.0' not a number between -90 and 90"),
            ({**options, 'altitude': 'nan'}, "--altitude: value 'nan' not a number"),
            ({**options, 'bifacial': True, 'transpose': 'hay-davies'},
             "--transpose: invalid value 'hay-davies', must be one of"),
        ]
        for case, message in cases:
            with self.subTest(options=case):
                self.assertEqual(run(GHI_TO_POA, case).returncode, 0)
                status, served = self.post('/ghi-to-poa', case)
                self.assertEqual(status, 400)
                self.assertIn(message, served['error'])

    def test_option_values(self):
        # numbers and booleans as strings, as the command takes them, and null
        # values the same as no value
        options = {**SITE, 'date': DAY + 'T10:00', 'pdc0': 5000, 'irradiance': 700,
                   'tracking': True, 'backtrack': True}
        _, expected = self.post('/pv-expected-power', options)
        strings = {k: str(v).lower() if isinstance(v, bool) else str(v)
                   for k, v in options.items()}
        _, served = self.post('/pv-expected-power', strings)
        self.assertEqual(served, expected)
        _, served = self.post('/pv-expected-power', {**options, 'albedo': None, 'poa': None})
        self.assertEqual(served, expected)


class ErrorTests(unittest.TestCase):
    """Errors, as JSON objects with an error message."""

    def setUp(self):
        self.conn = shared.connection()

    def tearDown(self):
        self.conn.close()

    def test_expected_power_errors_match_command(self):
        options = {**SITE, 'date': DAY + 'T12:00', 'pdc0': 5000, 'array-tilt': 20}
        cases = [
            options,
            {**options, 'irradiance': 5000},
            {**options, 'irradiance': 500, 'gcr': 2},
            {**options, 'irradiance': 500, 'latitude': 'north'},
            {**options, 'irradiance': 500, 'tracking': 'maybe'},
            {**options, 'irradiance': 500, 'racking': 'roof'},
            {**options, 'irradiance': 500, 'install-date': '2021-13-01'},
            {**options, 'irradiance': 500, 'date': 'nope'},
            {**options, 'irradiance': 500, 'zone': 'No/Zone'},
            {**options, 'irradiance': 500, 'transpose': 'foo'},
            {**options, 'irradiance': 500, 'loss-wiring-percent': 25},
            {**options, 'irradiance': 500, 'inverter-efficiency-curve': '10=96,20'},
            {**options, 'irradiance': 500, 'inverter-efficiency-curve': '10=96,50=97,100=80'},
            {**options, 'irradiance': 500, 'inverter-efficiency': 0.96,
             'inverter-efficiency-curve': '10=96,50=97,100=97'},
            {**options, 'irradiance': 500, 'bifacial': True, 'array-tilt': 60, 'gcr': 0.5,
             'pitch': 5, 'height': 0.5},
            {'irradiance': 500},
        ]
        for case in cases:
            with self.subTest(options=case):
                p = run(EXPECTED_POWER, case)
                self.assertEqual(p.returncode, 2)
                status, r, served = request(self.conn, 'POST', '/pv-expected-power', case)
                self.assertEqual(status, 400)
                self.assertEqual(served, {'error': p.stderr.strip()})
                # the connection stays open after an invalid request
                self.assertIsNone(r.getheader('Connection'))

    def test_request_errors(self):
        cases = [
            ('GET', '/pv-expected-power', None, 405, 'use POST'),
            ('POST', '/health', '{}', 405, 'use GET'),
            ('POST', '/nope', '{}', 404, 'not found'),
            ('GET', '/nope', None, 404, 'not found'),
            ('POST', '/ghi-to-poa', 'not json', 400, 'invalid JSON: '),
            ('POST', '/ghi-to-poa', b'\xff\xfe\x00', 400, 'invalid JSON: '),
            ('POST', '/ghi-to-poa', '[1, 2]', 400,
             'the request body must be a JSON object of options'),
            ('POST', '/ghi-to-poa', '{"latitude": [1]}', 400,
             '--latitude: value must be a number, boolean or string'),
            ('POST', '/ghi-to-poa', '{"help": true}', 400, "unknown option 'help'"),
            ('POST', '/ghi-to-poa', '{"--latitude": 1}', 400, "unknown option '--latitude'"),
            ('POST', '/ghi-to-poa', '{"pdc0": 5000}', 400, "unknown option 'pdc0'"),
            ('PUT', '/health', None, 501, "Unsupported method ('PUT')"),
        ]
        for method, path, body, status, message in cases:
            with self.subTest(method=method, path=path, body=body):
                conn = shared.connection()
                try:
                    actual, r, served = request(conn, method, path, body)
                finally:
                    conn.close()
                self.assertEqual(actual, status)
                self.assertEqual(r.getheader('Content-Type'), 'application/json')
                self.assertIn(message, served['error'])
                if status == 405:
                    self.assertEqual(r.getheader('Allow'), 'GET' if method == 'POST' else 'POST')

    def test_body_errors_close_connection(self):
        head = b'POST /pv-expected-power HTTP/1.1\r\nHost: localhost\r\n'
        cases = [
            (head + b'Content-Length: 70000\r\n\r\n', b'413 ', b'request body over 65536 bytes'),
            (head + b'Transfer-Encoding: chunked\r\n\r\n', b'411 ', b'Content-Length required'),
            (head + b'Content-Length: -1\r\n\r\n', b'400 ', b'invalid Content-Length'),
            (b'GET /a /b HTTP/1.1\r\n\r\n', b'400 ', b'Bad request syntax'),
        ]
        for data, status, message in cases:
            with self.subTest(request=data):
                # the server closes the connection after replying
                response = raw_request(shared.port, data)
                self.assertIn(status, response.split(b'\r\n')[0])
                self.assertIn(b'Connection: close', response)
                self.assertIn(message, response)

    def test_unexpected_error(self):
        # an exception from a calculation returns 500, and is logged with its
        # traceback; run the server in this process to make one happen
        module = load_server()

        def fail(**kwargs):
            raise RuntimeError('boom')

        module.CALCULATIONS['/ghi-to-poa'].function = fail
        server = module.Server(module.DEFAULT_HOST, 0)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            conn = http.client.HTTPConnection('127.0.0.1', server.server_address[1], timeout=10)
            with self.assertLogs('sn-pvlib-server', 'ERROR') as logs:
                status, _, served = request(conn, 'POST', '/ghi-to-poa',
                                            {**SITE, 'irradiance': 500})
            conn.close()
        finally:
            server.shutdown()
            server.server_close()
        self.assertEqual((status, served), (500, {'error': 'RuntimeError: boom'}))
        self.assertIn('/ghi-to-poa failed for {"latitude": -36.8509', logs.output[0])
        self.assertIn('Traceback', logs.output[0])


class ServerTests(unittest.TestCase):
    """The server's connections, lifetime and memory."""

    def test_health(self):
        conn = shared.connection()
        try:
            _, _, before = request(conn, 'GET', '/health')
            request(conn, 'POST', '/ghi-to-poa', {**SITE, 'irradiance': 500})
            request(conn, 'POST', '/ghi-to-poa', {**SITE, 'irradiance': 5000})
            status, _, after = request(conn, 'GET', '/health')
        finally:
            conn.close()
        self.assertEqual(status, 200)
        self.assertEqual(after['status'], 'ok')
        for k in ('python', 'pvlib', 'pandas', 'numpy', 'scipy'):
            self.assertTrue(after[k], k)
        self.assertGreater(after['uptime'], before['uptime'])
        self.assertEqual((after['requests'] - before['requests'],
                          after['errors'] - before['errors']), (2, 1))

    def test_kept_alive_without_stall(self):
        # without TCP_NODELAY a response's body waits for the client to
        # acknowledge its headers, which takes about 40 ms on a kept-alive
        # connection
        conn = shared.connection()
        try:
            request(conn, 'GET', '/health')
            sock = conn.sock
            times = []
            for _ in range(20):
                start = time.perf_counter()
                status, _, _ = request(conn, 'GET', '/health')
                times.append(time.perf_counter() - start)
                self.assertEqual(status, 200)
            self.assertIs(conn.sock, sock, 'one connection')
        finally:
            conn.close()
        self.assertLess(statistics.median(times), 0.02)

    def test_concurrent_clients(self):
        cases = [('/ghi-to-poa', {**SITE, 'date': DAY + 'T10:00', 'irradiance': 700,
                                  'array-azimuth': azimuth})
                 for azimuth in (0, 90, 180, 270)]
        cases += [('/pv-expected-power', {**options, 'pdc0': 5000, 'tracking': True})
                  for _, options in cases]
        conn = shared.connection()
        try:
            expected = [request(conn, 'POST', path, options)[2] for path, options in cases]
        finally:
            conn.close()
        failures = []

        def client(i: int):
            conn = shared.connection()
            try:
                for j in range(i, i + 24):
                    path, options = cases[j % len(cases)]
                    status, _, result = request(conn, 'POST', path, options)
                    if (status, result) != (200, expected[j % len(cases)]):
                        failures.append((path, options, status, result))
            except Exception as e:
                failures.append(e)
            finally:
                conn.close()

        clients = [threading.Thread(target=client, args=(i,)) for i in range(8)]
        for t in clients:
            t.start()
        for t in clients:
            t.join()
        self.assertEqual(failures, [])

    def test_slow_client_does_not_hold_up_others(self):
        # a client that stops part way through its request body
        with socket.create_connection(('127.0.0.1', shared.port)) as slow:
            slow.sendall(b'POST /pv-expected-power HTTP/1.1\r\nHost: localhost\r\n'
                         b'Content-Length: 100\r\n\r\n{"latitude": ')
            conn = shared.connection(timeout=10)
            try:
                start = time.perf_counter()
                status, _, _ = request(conn, 'POST', '/pv-expected-power',
                                       {**SITE, 'pdc0': 5000, 'irradiance': 700})
                elapsed = time.perf_counter() - start
            finally:
                conn.close()
        self.assertEqual(status, 200)
        self.assertLess(elapsed, 1)

    def test_idle_exit(self):
        server = ServerProcess('--idle-timeout', '1')
        try:
            conn = server.connection()
            self.assertEqual(request(conn, 'GET', '/health')[0], 200)
            # an open connection keeps the server running past the idle timeout
            time.sleep(1.6)
            self.assertIsNone(server.process.poll())
            self.assertEqual(request(conn, 'GET', '/health')[0], 200)
            conn.close()
            start = time.monotonic()
            # then it exits, 1 s after the connection closes, checking every 0.5 s
            server.process.wait(timeout=10)
            elapsed = time.monotonic() - start
        finally:
            log = server.stop()
        self.assertEqual(server.process.returncode, 0)
        self.assertGreater(elapsed, 0.9)
        self.assertLess(elapsed, 3)
        self.assertIn('exiting after 1 s without a connection', log)

    def test_host(self):
        # the shared server, started without --host, listens on 127.0.0.1;
        # Linux routes all of 127.0.0.0/8 to the loopback interface, so a
        # server can listen on 127.0.0.2 with nothing on 127.0.0.1's port
        self.assertIn('listening on 127.0.0.1:%d;' % shared.port, shared.started)
        if not can_listen('127.0.0.2'):
            self.skipTest('cannot listen on 127.0.0.2')
        server = ServerProcess('--host', '127.0.0.2', host='127.0.0.2')
        try:
            status, _, result = request(server.connection(), 'GET', '/health')
            with self.assertRaises(ConnectionRefusedError):
                socket.create_connection(('127.0.0.1', server.port), timeout=10).close()
        finally:
            log = server.stop()
        self.assertEqual(status, 200, result)
        self.assertIn('listening on 127.0.0.2:%d;' % server.port, server.started)
        self.assertNotIn('WARNING', log)

    def test_ipv6_host(self):
        if not can_listen('::1'):
            self.skipTest('no IPv6 loopback address')
        server = ServerProcess('--host', '::1', host='::1')
        try:
            status, _, result = request(server.connection(), 'POST', '/ghi-to-poa',
                                        {**SITE, 'irradiance': 500})
        finally:
            log = server.stop()
        self.assertEqual(status, 200, result)
        self.assertIn('listening on [::1]:%d;' % server.port, server.started)
        self.assertNotIn('WARNING', log)

    def test_invalid_address(self):
        # a host name can resolve to more than one address, such as localhost
        # to both 127.0.0.1 and ::1, and the server listens on one
        for args, error in ((['--host', 'localhost'],
                             "argument --host: invalid IP address: 'localhost'"),
                            (['--port', '65536'], "argument --port: invalid port: '65536'")):
            result = subprocess.run([sys.executable, SERVER, *args],
                                    capture_output=True, text=True, env=ENV, timeout=60)
            self.assertEqual(result.returncode, 2, args)
            self.assertIn(error, result.stderr)

    def test_warning_unless_loopback(self):
        # checked with the function that logs the address, so that no test
        # opens a port other computers can connect to
        module = load_server()
        for address, warns in ((('127.0.0.1', 8099), False), (('127.0.0.2', 8099), False),
                               (('::1', 8099, 0, 0), False), (('0.0.0.0', 8099), True),
                               (('::', 8099, 0, 0), True), (('192.168.1.2', 8099), True)):
            server = types.SimpleNamespace(server_address=address, versions={'pvlib': '0'})
            with self.assertLogs('sn-pvlib-server', 'INFO') as logs:
                module.log_listening(server, False)
            warnings = [r.getMessage() for r in logs.records if r.levelname == 'WARNING']
            self.assertEqual(len(warnings), 1 if warns else 0, address)
            if warns:
                self.assertTrue(warnings[0].startswith(
                    '%s is not a loopback address, and the server has no authentication'
                    % module.address_text(address)), warnings[0])

    @unittest.skipUnless(shutil.which('systemd-socket-activate'),
                         'needs systemd-socket-activate')
    def test_socket_activation(self):
        port = free_port()
        # systemd-socket-activate listens, starts the server on the first
        # connection with the listening socket, and passes only the environment
        # given with -E
        process = subprocess.Popen(
            ['systemd-socket-activate', '-l', '127.0.0.1:%d' % port,
             '-E', 'PYTHONDONTWRITEBYTECODE=1', sys.executable, SERVER, '--idle-timeout', '1'],
            stderr=subprocess.PIPE, text=True)
        try:
            for _ in range(100):
                try:
                    conn = http.client.HTTPConnection('127.0.0.1', port, timeout=60)
                    conn.connect()
                    break
                except ConnectionRefusedError:
                    time.sleep(0.05)
            status, _, result = request(conn, 'POST', '/ghi-to-poa', {**SITE, 'irradiance': 500})
            conn.close()
            process.wait(timeout=10)
        finally:
            if process.poll() is None:
                process.kill()
            log = process.communicate()[1]
        self.assertEqual(status, 200, result)
        self.assertIn('listening on 127.0.0.1:%d (systemd socket)' % port, log)
        self.assertIn('exiting after 1 s without a connection', log)
        self.assertEqual(process.returncode, 0)

    @unittest.skipUnless(os.path.exists('/proc/self/status'), 'needs /proc')
    def test_memory_steady(self):
        server = ServerProcess()
        conn = server.connection()

        def requests(n: int):
            for i in range(n):
                options = {**SITE, 'date': DAY + 'T10:00', 'irradiance': 300 + i % 500,
                           'array-azimuth': i % 360}
                if i % 2:
                    request(conn, 'POST', '/pv-expected-power', {**options, 'pdc0': 5000})
                else:
                    request(conn, 'POST', '/ghi-to-poa', options)

        try:
            requests(200)
            before = rss_mb(server.process.pid)
            requests(2000)
            after = rss_mb(server.process.pid)
        finally:
            conn.close()
            server.stop()
        self.assertLess(after - before, 10, 'MB from %.1f MB' % before)


if __name__ == '__main__':
    # sn_pvlib.py ignores warnings, as does this check
    unittest.main(warnings='ignore')
