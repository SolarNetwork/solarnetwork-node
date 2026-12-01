"""Calculate the expected power of a PV array from an irradiance reading, using pvlib.

Prints a JSON object with the expected DC and AC power of one PV array at one
moment, and the values that went into them. Run with --help for the options.

The calculation is expected_power() in sn_pvlib.py, beside this script, which
the pvlib server sn-pvlib-server.py also uses, so the two give the same results.
"""

import json
import sys

import sn_pvlib


def main(argv=None):
    try:
        options = sn_pvlib.parse(sn_pvlib.expected_power_parser(), argv)
        result = sn_pvlib.expected_power(**options)
    except sn_pvlib.InputError as e:
        print(e, file=sys.stderr)
        sys.exit(2)
    except Exception as e:
        print('%s: %s' % (type(e).__name__, e), file=sys.stderr)
        sys.exit(2)
    print(json.dumps(result))


if __name__ == '__main__':
    main()
