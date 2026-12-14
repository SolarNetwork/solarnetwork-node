"""Developer checks of the expected power calculation, using unittest.

    python def/pv-expected-power-check.py

Checks expected_power() in sn_pvlib.py, and the pv-expected-power.py command
over it. The pvlib server's own checks are in sn-pvlib-server-check.py.

1. Cross-checks the expected power against pvlib's own ModelChain, run from the
   same GHI, DNI and DHI (pvlib transposition, physical IAM, SAPM cell
   temperature, PVWatts DC, losses and inverter), for fixed and tracking arrays
   through a day, and with PVWatts' low-light adjustment.
2. Checks that the POA irradiance values match those of ghi-to-poa.py for the
   same options, so the POA and expected power filters agree.
3. Cross-checks the AC power with an inverter efficiency curve against pvlib's
   Sandia model of the inverter in its CEC library that the curve is taken
   from, and checks the curve's fit and errors.
4. Checks the irradiance inputs, the other options, and the command's output
   and errors.
"""

import warnings

warnings.simplefilter('ignore')

import argparse  # noqa: E402
import json  # noqa: E402
import math  # noqa: E402
import os  # noqa: E402
import subprocess  # noqa: E402
import sys  # noqa: E402
import unittest  # noqa: E402

import pandas as pd  # noqa: E402
from pvlib import inverter  # noqa: E402
from pvlib.location import Location  # noqa: E402
from pvlib.modelchain import ModelChain  # noqa: E402
from pvlib.pvsystem import (Array, FixedMount, PVSystem, SingleAxisTrackerMount,  # noqa: E402
                             pvwatts_dc, pvwatts_losses, retrieve_sam)
from pvlib.temperature import TEMPERATURE_MODEL_PARAMETERS  # noqa: E402

import sn_pvlib  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, 'pv-expected-power.py')
GHI_TO_POA = os.path.join(HERE, 'ghi-to-poa.py')
LIBRARY = os.path.abspath(sn_pvlib.__file__)

SITE = {'latitude': -36.8509, 'longitude': 174.7645, 'altitude': 10, 'zone': 'Pacific/Auckland'}
LOCATION = Location(SITE['latitude'], SITE['longitude'], tz=SITE['zone'], altitude=SITE['altitude'])
DAY = '2026-11-19'

# an inverter efficiency curve as a datasheet gives it
CURVE = '10=96.2, 20=97.6, 30=97.9, 50=98.1, 75=98.0, 100=97.8'

# expected_power() argument names that differ from their option names
OPTION_NAMES = {'ghi': '--irradiance', 'transposition_model': '--transpose'}


def options(**kwargs) -> list:
    """Command arguments for expected_power() arguments."""
    args = []
    for k, v in kwargs.items():
        args.append(OPTION_NAMES.get(k, '--' + k.replace('_', '-')))
        args.append(str(v).lower() if isinstance(v, bool) else str(v))
    return args


def run(script: str, args: list) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, script] + args, capture_output=True, text=True)


def clear_sky_ghi(when: str) -> float:
    times = pd.DatetimeIndex([when], tz=SITE['zone'])
    return float(LOCATION.get_clearsky(times)['ghi'].iloc[0])


def model_chain_ac(when: str, mount, weather: dict, losses: dict, pdc0: float, gamma_pdc: float,
                   racking: str, inverter_pdc0: float, eta: float, model: str, k=None) -> float:
    """The AC power from pvlib's ModelChain.run_model(), with the PVWatts
    low-light adjustment, capped at 1000 W/m^2, for a `k`."""
    times = pd.DatetimeIndex([when], tz=SITE['zone'])
    module_parameters = {'pdc0': pdc0, 'gamma_pdc': gamma_pdc}
    if k is not None:
        module_parameters.update(k=k, cap_adjustment=True)
    system = PVSystem(
        arrays=[Array(mount, module_parameters=module_parameters,
                      temperature_model_parameters=TEMPERATURE_MODEL_PARAMETERS['sapm'][racking])],
        inverter_parameters={'pdc0': inverter_pdc0, 'eta_inv_nom': eta},
        losses_parameters=losses)
    mc = ModelChain(system, LOCATION, dc_model='pvwatts', ac_model='pvwatts',
                    aoi_model='physical', spectral_model='no_loss', temperature_model='sapm',
                    losses_model='pvwatts', transposition_model=model)
    mc.run_model(pd.DataFrame({k: [v] for k, v in weather.items()}, index=times))
    return max(0.0, float(mc.results.ac.fillna(0).iloc[0]))


class ModelChainTests(unittest.TestCase):
    """The expected power agrees with pvlib's ModelChain."""

    # (description, expected_power() arguments, ModelChain mount, transposition model)
    ARRAYS = [
        ('fixed north 20', {'array_tilt': 20, 'array_azimuth': 0},
         FixedMount(20, 0), 'haydavies'),
        ('fixed east 15 perez-driesse', {'array_tilt': 15, 'array_azimuth': 90,
                                         'transposition_model': 'perez-driesse'},
         FixedMount(15, 90), 'perez-driesse'),
        ('tracker backtrack', {'tracking': True, 'axis_azimuth': 0, 'backtrack': True,
                               'gcr': 0.35},
         SingleAxisTrackerMount(axis_azimuth=0, backtrack=True, gcr=0.35), 'haydavies'),
    ]

    def check(self, when, ghi, kwargs, mount, model, temp_module=None,
              loss_low_light_percent=None, k=None):
        # 12 C air: ModelChain also gives the air temperature to the sun position,
        # where pvlib's default (and so ghi-to-poa.py's) is 12 C
        weather = {'temp_air': 12.0, 'wind_speed': 2.0}
        if temp_module is not None:
            weather['module_temperature'] = temp_module
        mine = sn_pvlib.expected_power(**SITE, date=when, ghi=ghi, pdc0=10000, ac_rating=8000,
                                   gamma_pdc=-0.0035, temp_air=12, wind_speed=2,
                                   temp_module=temp_module,
                                   loss_low_light_percent=loss_low_light_percent, **kwargs)
        ref = model_chain_ac(when, mount,
                             {'ghi': mine['ghi'], 'dni': mine['dni'], 'dhi': mine['dhi'],
                              **weather},
                             sn_pvlib.DEFAULT_LOSSES, 10000, -0.0035, sn_pvlib.DEFAULT_RACKING,
                             8000 / 0.96, 0.96, model, k=k)
        self.assertAlmostEqual(mine['p_ac'], ref, delta=max(1e-6 * ref, 1e-6),
                               msg='%s at %s, GHI %s' % (kwargs, when, ghi))

    def test_through_a_day(self):
        for hour in range(6, 21):
            when = '%sT%02d:15:00' % (DAY, hour)
            cs = clear_sky_ghi(when)
            for factor in (0.3, 1.0):
                for desc, kwargs, mount, model in self.ARRAYS:
                    with self.subTest(array=desc, when=when, ghi_factor=factor):
                        self.check(when, cs * factor, kwargs, mount, model)

    def test_module_temperature(self):
        when = DAY + 'T12:30:00'
        for desc, kwargs, mount, model in self.ARRAYS:
            with self.subTest(array=desc):
                self.check(when, clear_sky_ghi(when), kwargs, mount, model, temp_module=48)

    def test_low_light_loss(self):
        # pvlib's example: a 5% lower efficiency at 200 W/m^2 is k = 0.01
        for hour in (7, 9, 12):
            when = '%sT%02d:15:00' % (DAY, hour)
            cs = clear_sky_ghi(when)
            for factor in (0.2, 1.0):
                for desc, kwargs, mount, model in self.ARRAYS:
                    with self.subTest(array=desc, when=when, ghi_factor=factor):
                        self.check(when, cs * factor, kwargs, mount, model,
                                   loss_low_light_percent=5, k=0.01)


class GhiToPoaTests(unittest.TestCase):
    """The POA irradiance values match ghi-to-poa.py's."""

    ARRAYS = [
        {'array_tilt': 20, 'array_azimuth': 0},
        {'array_tilt': 15, 'array_azimuth': 90, 'transposition_model': 'perez-driesse',
         'albedo': 0.2},
        {'tracking': True, 'axis_azimuth': 0, 'backtrack': True, 'gcr': 0.35, 'max_angle': 60},
        {'array_tilt': 25, 'array_azimuth': 350, 'bifacial': True, 'bifaciality': 0.7,
         'gcr': 0.4, 'height': 1.8, 'pitch': 5},
        {'tracking': True, 'backtrack': True, 'gcr': 0.35, 'bifacial': True,
         'bifaciality': 0.7, 'albedo': 0.2, 'height': 2, 'pitch': 5.7},
    ]

    def test_poa_matches(self):
        for hour in ('08:00', '12:30', '17:00'):
            when = '%sT%s:00' % (DAY, hour)
            ghi = round(clear_sky_ghi(when) * 0.9, 3)
            for kwargs in self.ARRAYS:
                with self.subTest(array=kwargs, when=when):
                    p = run(GHI_TO_POA, options(**SITE, date=when, ghi=ghi, **kwargs))
                    self.assertEqual(p.returncode, 0, p.stderr)
                    expected = json.loads(p.stdout)
                    mine = sn_pvlib.expected_power(**SITE, date=when, ghi=ghi, pdc0=1000, **kwargs)
                    keys = [k for k in expected
                            if k in mine and isinstance(expected[k], float)]
                    self.assertIn('poa_global', keys)
                    for k in keys:
                        self.assertAlmostEqual(mine[k], expected[k],
                                               delta=1e-9 * max(1, abs(expected[k])), msg=k)


class InverterCurveTests(unittest.TestCase):
    """An inverter efficiency curve, with pvlib's Sandia model fitted to it."""

    WHEN = DAY + 'T12:00:00'
    # an inverter in pvlib's CEC library, and the loads of the CEC efficiency
    # test, in percent of the AC rating
    INVERTER = 'SMA_America__SB5_0_1SP_US_40__240V_'
    LOADS = (10, 20, 30, 50, 75, 100)

    def power(self, **kwargs):
        args = {**SITE, 'date': self.WHEN, 'pdc0': 6000, 'array_tilt': 20, 'temp_air': 17}
        args.update(kwargs)
        return sn_pvlib.expected_power(**args)

    def test_reproduces_sandia_inverter(self):
        # the efficiency curve of the inverter's Sandia model at its nominal DC
        # voltage, where the model is a quadratic in the DC power, as the fit
        # is, so the fit gives the model back
        inv = retrieve_sam('cecinverter')[self.INVERTER]
        paco, pdco, pso, c0 = (float(inv[k]) for k in ('Paco', 'Pdco', 'Pso', 'C0'))
        slope = paco / (pdco - pso) - c0 * (pdco - pso)
        curve = []
        for load in self.LOADS:
            p_ac = load / 100 * paco
            # the DC input for it, where c0 y^2 + slope y = p_ac, y = p_dc - Pso
            p_dc = pso + 2 * p_ac / (slope + math.sqrt(slope ** 2 + 4 * c0 * p_ac))
            curve.append((load, 100 * p_ac / p_dc))
        for ghi in (30, 100, 300, 600, 900, 1100):
            with self.subTest(ghi=ghi):
                r = self.power(ghi=ghi, ac_rating=paco, inverter_efficiency_curve=curve)
                self.assertGreater(r['p_dc'], pso)
                self.assertAlmostEqual(r['p_ac'],
                                       float(inverter.sandia(inv['Vdco'], r['p_dc'], inv)),
                                       delta=1e-6 * paco)
        # without an AC rating, the inverter's DC input at full output is the
        # array's DC rating
        r = self.power(ghi=600, inverter_efficiency_curve=curve)
        self.assertAlmostEqual(r['pac0'], 6000 * paco / pdco, delta=1e-6)

    def test_fits_datasheet_points(self):
        curve = sn_pvlib.efficiency_curve(CURVE)
        params = sn_pvlib.inverter_curve_parameters(curve, 6000, 5000)
        self.assertEqual([params[k] for k in ('Paco', 'C1', 'C2', 'C3', 'Pnt')], [5000, 0, 0, 0, 0])
        self.assertGreater(params['Pso'], 0)
        self.assertGreater(params['Pdco'], 5000)
        # a quadratic through six points: within 0.05 points of each efficiency
        for load, efficiency in curve:
            with self.subTest(load=load):
                p_dc = load / 100 * 5000 / (efficiency / 100)
                fitted = 100 * float(inverter.sandia(params['Vdco'], p_dc, params)) / p_dc
                self.assertAlmostEqual(fitted, efficiency, delta=0.05)

    def test_flat_curve(self):
        r = self.power(ghi=600, inverter_efficiency_curve=[(10, 97), (50, 97), (100, 97)])
        self.assertAlmostEqual(r['p_ac'], 0.97 * r['p_dc'], delta=1e-6)
        self.assertAlmostEqual(r['pac0'], 0.97 * 6000, delta=1e-6)

    def test_falling_curve_starts_at_zero(self):
        # a quadratic through these points has AC output with no DC input, so
        # it is fitted through 0 instead
        params = sn_pvlib.inverter_curve_parameters([(10, 98), (50, 97), (100, 96)], 6000, 5000)
        self.assertEqual(params['Pso'], 0)
        efficiencies = [float(inverter.sandia(params['Vdco'], p_dc, params)) / p_dc
                        for p_dc in (10, 500, 2500, 5000)]
        self.assertEqual(efficiencies, sorted(efficiencies, reverse=True))
        self.assertTrue(0.98 < efficiencies[0] < 0.99, efficiencies)

    def test_clipping(self):
        curve = sn_pvlib.efficiency_curve(CURVE)
        r = self.power(ghi=900, ac_rating=3000, inverter_efficiency_curve=curve)
        self.assertEqual((r['pac0'], r['p_ac'], r['clipping']), (3000, 3000, True))
        r = self.power(ghi=600, inverter_efficiency_curve=curve)
        self.assertFalse(r['clipping'])

    def test_holds_ac_rating_past_peak(self):
        # this curve's quadratic falls below the AC rating again from about
        # twice its DC input at full output, where the inverter holds its AC
        # rating
        curve = sn_pvlib.efficiency_curve('20=75, 40=95, 60=99, 100=88')
        params = sn_pvlib.inverter_curve_parameters(curve, 15000, 5000)
        r = self.power(ghi=1000, pdc0=15000, ac_rating=5000, inverter_efficiency_curve=curve)
        self.assertLess(float(inverter.sandia(params['Vdco'], r['p_dc'], params)), 5000)
        self.assertEqual((r['p_ac'], r['clipping']), (5000, True))

    def test_below_start_is_zero(self):
        # not the Sandia model's -Pnt, which is -0.0 here
        curve = sn_pvlib.efficiency_curve(CURVE)
        night = self.power(date=DAY + 'T23:00:00', ghi=0, inverter_efficiency_curve=curve)
        low = self.power(ghi=1, inverter_efficiency_curve=curve)
        self.assertLess(low['p_dc'], sn_pvlib.inverter_curve_parameters(curve, 6000)['Pso'])
        for r in (night, low):
            self.assertEqual((r['p_ac'], math.copysign(1, r['p_ac']), r['clipping']),
                             (0, 1, False))

    def test_parses_map_list(self):
        self.assertEqual(sn_pvlib.efficiency_curve(' 10 = 96.2 ,20=97.6,, 100=97.8, '),
                         [(10, 96.2), (20, 97.6), (100, 97.8)])
        for s in ('10=96.2,20', '10=96.2,x=97', '10=96.2;20=97.6', '10=96=97'):
            with self.subTest(s=s):
                with self.assertRaises(argparse.ArgumentTypeError):
                    sn_pvlib.efficiency_curve(s)

    def test_errors(self):
        cases = [
            ([(10, 96), (100, 97)], 'at least 3 load=efficiency pairs are required'),
            ([(0, 90), (50, 97), (100, 97)],
             "load '0' not a number between 0 (exclusive) and 100"),
            ([(10, 96), (50, 97), (110, 97)], "load '110' not a number"),
            # fractions, not percentages
            ([(0.1, 0.96), (0.5, 0.97), (1, 0.97)],
             "efficiency '0.96' not a number between 50 and 100 (exclusive)"),
            ([(10, 96), (50, 100), (100, 97)], "efficiency '100' not a number"),
            ([(10, 96), (50, math.nan), (100, 97)], "efficiency 'nan' not a number"),
            ([(10, 96), (50, 97), (10, 96.5)], "load '10' given more than once"),
            ([(10, 96), (50, 97), (100, 80)], 'the fitted curve reaches 100% efficiency'),
            ([(10, 96), (30, 97), (50, 60)], 'the curve does not fit the Sandia inverter model'),
        ]
        for curve, message in cases:
            with self.subTest(curve=curve):
                with self.assertRaises(sn_pvlib.InputError) as caught:
                    self.power(ghi=600, inverter_efficiency_curve=curve)
                self.assertIn('--inverter-efficiency-curve: ' + message, str(caught.exception))
        with self.assertRaises(sn_pvlib.InputError) as caught:
            self.power(ghi=600, inverter_efficiency=0.96,
                       inverter_efficiency_curve=sn_pvlib.efficiency_curve(CURVE))
        self.assertEqual(str(caught.exception),
                         '--inverter-efficiency-curve: not allowed with --inverter-efficiency')


class BehaviourTests(unittest.TestCase):
    """The irradiance inputs and other options."""

    WHEN = DAY + 'T09:00:00'

    def power(self, **kwargs):
        args = {**SITE, 'date': self.WHEN, 'pdc0': 6000, 'array_tilt': 15, 'array_azimuth': 90,
                'temp_air': 17}
        args.update(kwargs)
        return sn_pvlib.expected_power(**args)

    def test_poa_in_plane_is_effective(self):
        r = self.power(poa=800)
        self.assertEqual(r['irradiance_source'], 'poa')
        self.assertEqual(r['poa_global'], 800)
        self.assertEqual(r['effective_irradiance'], 800)
        self.assertNotIn('ghi', r)

    def test_poa_in_plane_wins_over_ghi(self):
        r = self.power(poa=800, ghi=600)
        self.assertEqual(r['irradiance_source'], 'poa')
        self.assertEqual(r['effective_irradiance'], 800)
        self.assertEqual(r['p_ac'], self.power(poa=800)['p_ac'])

    def test_poa_sensor_at_array_orientation_is_in_plane(self):
        r = self.power(poa=800, poa_sensor_tilt=15, poa_sensor_azimuth=90)
        self.assertEqual(r['irradiance_source'], 'poa')

    def test_poa_sensor_round_trip(self):
        # a reading on the east-facing sensor, from a GHI between search steps,
        # models the west-facing array as that GHI does
        ghi = 612.34
        east = self.power(ghi=ghi)
        west = self.power(ghi=ghi, array_azimuth=270)
        r = self.power(poa=east['poa_global'], poa_sensor_azimuth=90, array_azimuth=270)
        self.assertEqual(r['irradiance_source'], 'ghi_from_poa')
        self.assertAlmostEqual(r['ghi'], ghi, delta=0.01)
        self.assertAlmostEqual(r['poa_global'], west['poa_global'], delta=0.01)
        self.assertAlmostEqual(r['p_ac'], west['p_ac'], delta=0.1)

    def test_poa_sensor_not_used_with_ghi(self):
        r = self.power(ghi=600, poa=900, poa_sensor_azimuth=0)
        self.assertEqual(r['irradiance_source'], 'ghi')
        self.assertEqual(r['p_ac'], self.power(ghi=600)['p_ac'])

    def test_horizontal_poa_sensor_reads_ghi(self):
        for poa, ghi in ((612.34, 612.34), (1990, sn_pvlib.GHI_SEARCH_MAX)):
            with self.subTest(poa=poa):
                r = self.power(poa=poa, poa_sensor_tilt=0)
                self.assertAlmostEqual(r['ghi'], ghi, delta=0.01)

    def test_poa_sensor_facing_away_takes_lowest_ghi(self):
        # in the morning the POA of a steep west-facing plane rises then falls
        # with GHI, as more of the sky irradiance comes from the sun; so the POA
        # at GHI 900 is also the POA at a lower GHI
        def west_poa(ghi):
            return self.power(ghi=ghi, array_tilt=60, array_azimuth=270)['poa_global']

        reading = west_poa(900)
        self.assertGreater(west_poa(300), reading, 'POA rises then falls')
        r = self.power(poa=reading, poa_sensor_tilt=60, poa_sensor_azimuth=270)
        self.assertLess(r['ghi'], 300)
        self.assertAlmostEqual(west_poa(r['ghi']), reading, delta=0.01)

    def test_bifacial_poa_only_models_rear(self):
        r = self.power(poa=800, bifacial=True, bifaciality=0.7)
        self.assertEqual(r['irradiance_source'], 'poa')
        self.assertEqual(r['irradiance_source_back'], 'ghi_from_poa')
        self.assertEqual(r['poa_front'], 800)
        self.assertGreater(r['poa_back'], 0)
        self.assertGreater(r['poa_global'], 800)
        self.assertEqual(r['effective_irradiance'], r['poa_global'])
        self.assertIn('ghi', r)

    def test_bifacial_rear_reading(self):
        # in place of the modelled rear, so without a sky irradiance
        r = self.power(poa=800, poa_back=120, bifacial=True, bifaciality=0.75,
                       shade_factor=-0.05, transmission_factor=-0.1)
        self.assertEqual((r['irradiance_source'], r['irradiance_source_back']), ('poa', 'poa'))
        self.assertEqual((r['poa_front'], r['poa_back']), (800, 120))
        self.assertAlmostEqual(r['poa_global'], 800 + 120 * 0.75 * 0.95 * 0.9, delta=1e-9)
        self.assertEqual(r['effective_irradiance'], r['poa_global'])
        self.assertNotIn('ghi', r)

    def test_bifacial_rear_reading_with_ghi(self):
        # the front transposed from the GHI reading, and the rear reading
        modelled = self.power(ghi=600, bifacial=True)
        r = self.power(ghi=600, poa_back=150, bifacial=True)
        self.assertEqual(modelled['irradiance_source_back'], 'ghi')
        self.assertEqual((r['irradiance_source'], r['irradiance_source_back']), ('ghi', 'poa'))
        self.assertEqual((r['poa_front'], r['poa_back']), (modelled['poa_front'], 150))
        weight = 0.8 * (1 - 0.02)
        self.assertAlmostEqual(r['poa_global'], r['poa_front'] + 150 * weight, delta=1e-9)
        self.assertAlmostEqual(r['effective_irradiance'] - modelled['effective_irradiance'],
                               (150 - modelled['poa_back']) * weight, delta=1e-9)

    def test_rear_reading_weighted_as_modelled_rear(self):
        # a rear reading of the modelled rear irradiance gives the same power,
        # as it is weighted as infinite sheds weights the modelled one
        bifacial = {'bifacial': True, 'bifaciality': 0.75, 'shade_factor': -0.05,
                    'transmission_factor': -0.1}
        for reading in ({'ghi': 600}, {'poa': 800}, {'poa': 800, 'tracking': True}):
            with self.subTest(**reading):
                modelled = self.power(**reading, **bifacial)
                r = self.power(**reading, poa_back=modelled['poa_back'], **bifacial)
                self.assertEqual(r['irradiance_source_back'], 'poa')
                for k in ('poa_global', 'effective_irradiance', 'temp_cell', 'p_dc', 'p_ac'):
                    self.assertAlmostEqual(r[k], modelled[k],
                                           delta=1e-9 * max(1, abs(modelled[k])), msg=k)

    def test_rear_reading_only_bifacial(self):
        r = self.power(ghi=600, poa_back=150)
        self.assertNotIn('irradiance_source_back', r)
        self.assertNotIn('poa_back', r)
        self.assertEqual(r['p_ac'], self.power(ghi=600)['p_ac'])

    def test_negative_tilt_faces_other_way(self):
        r = self.power(ghi=600, array_tilt=-15, array_azimuth=270)
        self.assertEqual((r['surface_tilt'], r['surface_azimuth']), (15, 90))
        self.assertEqual(r['p_ac'], self.power(ghi=600)['p_ac'])

    def test_night_is_zero(self):
        for ghi in (0, -2.5):
            with self.subTest(ghi=ghi):
                r = self.power(date=DAY + 'T23:00:00', ghi=ghi)
                self.assertEqual((r['p_dc'], r['p_ac'], r['clipping']), (0, 0, False))

    def test_negative_reading_is_zero(self):
        r = self.power(poa=-3)
        self.assertEqual((r['poa_global'], r['p_ac']), (0, 0))
        r = self.power(poa=800, poa_back=-2, bifacial=True)
        self.assertEqual((r['poa_back'], r['poa_global']), (0, 800))

    def test_impossible_ghi_caps_dni(self):
        # far more GHI than the sun can give at 78 degrees zenith
        r = self.power(date=DAY + 'T07:05:00', ghi=500)
        self.assertLess(r['dni'], 1415)
        self.assertGreaterEqual(r['poa_sky_diffuse'], 0)
        self.assertAlmostEqual(r['ghi'], r['dni'] * math.cos(math.radians(r['zenith'])) + r['dhi'],
                               delta=1e-9)

    def test_clipping(self):
        r = self.power(ghi=600, ac_rating=2000)
        self.assertAlmostEqual(r['pac0'], 2000, delta=1e-9)
        self.assertEqual(r['p_ac'], r['pac0'])
        self.assertTrue(r['clipping'])
        r = self.power(ghi=600)
        self.assertFalse(r['clipping'])
        self.assertAlmostEqual(r['pac0'], 6000 * 0.96, delta=1e-9)

    def test_degradation(self):
        new = self.power(ghi=600)
        old = self.power(ghi=600, install_date='2022-11-19', degradation_rate=0.006)
        self.assertAlmostEqual(old['age'], 1461 / 365.25, delta=1e-12)
        self.assertAlmostEqual(old['degradation_factor'], 0.994 ** 4, delta=1e-12)
        self.assertAlmostEqual(old['p_dc'], new['p_dc'] * old['degradation_factor'], delta=1e-9)
        future = self.power(ghi=600, install_date='2027-01-01')
        self.assertEqual((future['age'], future['degradation_factor']), (0, 1))

    def test_loss_percent(self):
        none = self.power(ghi=600, loss_percent=0)
        some = self.power(ghi=600, loss_percent=20)
        self.assertAlmostEqual(some['p_dc'], none['p_dc'] * 0.8, delta=1e-9)
        self.assertAlmostEqual(self.power(ghi=600)['loss_percent'], 11.418206895118, delta=1e-9)
        # the default less its 2% for wiring, as the docs give it
        self.assertEqual(sn_pvlib.DEFAULT_LOSSES['wiring'], 2)
        self.assertAlmostEqual(pvwatts_losses(**dict(sn_pvlib.DEFAULT_LOSSES, wiring=0)),
                               9.6104151991, delta=1e-9)

    def test_low_light_loss(self):
        for poa in (50, 200, 600, 1000, 1300):
            with self.subTest(poa=poa):
                none = self.power(poa=poa)
                r = self.power(poa=poa, loss_low_light_percent=5)
                self.assertNotIn('loss_low_light_percent', none)
                self.assertEqual(r['loss_low_light_percent'], 5)
                self.assertEqual(r['temp_cell'], none['temp_cell'])
                # pvlib's example: a 5% lower efficiency at 200 W/m^2 is k = 0.01
                expected = pvwatts_dc(poa, r['temp_cell'], 6000, -0.004, k=0.01,
                                      cap_adjustment=True) * (100 - r['loss_percent']) / 100
                self.assertAlmostEqual(r['p_dc'], expected, delta=1e-9)
                if poa < 1000:
                    self.assertLess(r['p_dc'], none['p_dc'])
                else:
                    self.assertEqual(r['p_dc'], none['p_dc'])
        # at 200 W/m^2, 5% of the power at 25 C
        none = self.power(poa=200)
        r = self.power(poa=200, loss_low_light_percent=5)
        self.assertAlmostEqual(none['p_dc'] - r['p_dc'],
                               0.05 * 200 / 1000 * 6000 * (100 - none['loss_percent']) / 100,
                               delta=1e-9)

    def test_wiring_loss(self):
        # 2% at the DC rating, and 1% at half of it, with the module temperature
        # for a cell at 25 C
        for poa, temp_module, p_dc in ((1000, 22, 6000 * 0.98), (500, 23.5, 3000 * 0.99)):
            with self.subTest(poa=poa):
                r = self.power(poa=poa, temp_module=temp_module, loss_percent=0,
                               loss_wiring_percent=2)
                self.assertAlmostEqual(r['temp_cell'], 25, delta=1e-9)
                self.assertAlmostEqual(r['p_dc'], p_dc, delta=1e-9)
                self.assertEqual(r['loss_wiring_percent'], 2)
        # after the other losses
        none = self.power(ghi=600)
        r = self.power(ghi=600, loss_wiring_percent=2)
        self.assertNotIn('loss_wiring_percent', none)
        self.assertAlmostEqual(r['p_dc'], none['p_dc'] * (1 - 0.02 * none['p_dc'] / 6000),
                               delta=1e-9)

    def test_module_temperature(self):
        r = self.power(ghi=600, temp_module=45)
        deltaT = TEMPERATURE_MODEL_PARAMETERS['sapm'][sn_pvlib.DEFAULT_RACKING]['deltaT']
        self.assertAlmostEqual(r['temp_cell'], 45 + r['poa_global'] / 1000 * deltaT, delta=1e-9)

    def test_date_with_offset(self):
        self.assertEqual(self.power(ghi=600, date=DAY + 'T09:00:00+13:00')['p_ac'],
                         self.power(ghi=600)['p_ac'])

    def test_repeated_local_time(self):
        # 02:30 happens twice when New Zealand daylight saving time ends
        self.assertEqual(self.power(ghi=0, date='2026-04-05T02:30:00')['p_ac'], 0)

    def test_no_warnings_from_library(self):
        # the command and the server ignore warnings, so check here that pvlib
        # does not warn about how sn_pvlib.py calls it, such as a deprecated
        # argument
        cases = [{'ghi': 600}, {'poa': 800}, {'poa': 800, 'poa_sensor_azimuth': 270},
                 {'ghi': 600, 'tracking': True, 'backtrack': True},
                 {'ghi': 600, 'bifacial': True}, {'poa': 800, 'tracking': True, 'bifacial': True},
                 {'ghi': 600, 'temp_module': 40, 'install_date': '2020-01-01'},
                 {'poa': 800, 'poa_back': 100, 'bifacial': True},
                 {'ghi': 600, 'poa_back': 100, 'tracking': True, 'bifacial': True},
                 {'ghi': 150, 'loss_low_light_percent': 3, 'loss_wiring_percent': 2},
                 {'ghi': 0, 'loss_low_light_percent': 3, 'loss_wiring_percent': 2},
                 {'ghi': 600, 'inverter_efficiency_curve': sn_pvlib.efficiency_curve(CURVE)},
                 {'ghi': 0, 'inverter_efficiency_curve': [(10, 98), (50, 97), (100, 96)]}]
        for kwargs in cases:
            with self.subTest(**kwargs):
                with warnings.catch_warnings(record=True) as caught:
                    warnings.simplefilter('always')
                    self.power(**kwargs)
                ours = ['%s:%s %s' % (os.path.basename(w.filename), w.lineno, w.message)
                        for w in caught if os.path.abspath(w.filename) == LIBRARY]
                self.assertEqual(ours, [])


class CommandTests(unittest.TestCase):
    """The command's output and errors."""

    ARGS = options(**SITE, pdc0=5000, array_tilt=20, date=DAY + 'T12:00:00')

    def test_prints_json(self):
        p = run(SCRIPT, self.ARGS + ['--irradiance', '800', '--tracking', 'false'])
        self.assertEqual((p.returncode, p.stderr), (0, ''))
        r = json.loads(p.stdout)
        self.assertGreater(r['p_ac'], 0)
        for k in ('temp_air', 'wind_speed', 'temp_cell', 'p_dc', 'clipping'):
            self.assertIn(k, r)

    def test_rear_reading_and_loss_options(self):
        p = run(SCRIPT, self.ARGS + options(poa=800, poa_back=100, bifacial=True,
                                            loss_low_light_percent=3, loss_wiring_percent=1.5))
        self.assertEqual((p.returncode, p.stderr), (0, ''))
        r = json.loads(p.stdout)
        self.assertEqual((r['irradiance_source_back'], r['poa_back']), ('poa', 100))
        self.assertEqual((r['loss_low_light_percent'], r['loss_wiring_percent']), (3, 1.5))

    def test_inverter_efficiency_curve(self):
        p = run(SCRIPT, self.ARGS + options(irradiance=800, ac_rating=4500,
                                            inverter_efficiency_curve=CURVE))
        self.assertEqual((p.returncode, p.stderr), (0, ''))
        curve = sn_pvlib.efficiency_curve(CURVE)
        expected = sn_pvlib.expected_power(**SITE, pdc0=5000, array_tilt=20, date=DAY + 'T12:00:00',
                                           ghi=800, ac_rating=4500, inverter_efficiency_curve=curve)
        self.assertEqual(json.loads(p.stdout), expected)

    def test_errors(self):
        cases = [
            ([], '--irradiance or --poa is required'),
            (['--irradiance', '5000'], "--irradiance: value '5000.0' not a number up to 2000"),
            (['--irradiance', '500', '--gcr', '2'], '--gcr: value'),
            (['--irradiance', '500', '--tracking', 'maybe'], "invalid boolean value 'maybe'"),
            (['--irradiance', '500', '--racking', 'roof'], 'invalid choice'),
            (['--irradiance', '500', '--install-date', '2021-13-01'], 'invalid date'),
            (['--irradiance', '500', '--date', 'nope'], "--date: invalid date 'nope'"),
            (['--irradiance', '500', '--zone', 'No/Zone'], "--zone: invalid time zone 'No/Zone'"),
            (['--irradiance', '500', '--transpose', 'foo'], "--transpose: invalid value 'foo'"),
            (['--irradiance', '500', '--bifacial', 'true', '--array-tilt', '60',
              '--gcr', '0.5', '--pitch', '5', '--height', '0.5'],
             '--height: value 0.5 not above lower module edge drop'),
            (['--irradiance', '500', '--bifacial', 'true', '--tracking', 'true',
              '--axis-tilt', '10'], '--axis-tilt: value 10.0 not supported in bifacial mode'),
            (['--irradiance', '500', '--poa-back', '2500'],
             "--poa-back: value '2500.0' not a number up to 2000"),
            (['--irradiance', '500', '--loss-low-light-percent', '21'],
             "--loss-low-light-percent: value '21.0' not a number between 0 and 20"),
            (['--irradiance', '500', '--loss-wiring-percent', '-1'],
             "--loss-wiring-percent: value '-1.0' not a number between 0 and 20"),
            (['--irradiance', '500', '--inverter-efficiency-curve', '10=96, 20'],
             "argument --inverter-efficiency-curve: invalid load=efficiency pair '20'"),
            (['--irradiance', '500', '--inverter-efficiency-curve', '10=96,50=97'],
             '--inverter-efficiency-curve: at least 3 load=efficiency pairs are required'),
            (['--irradiance', '500', '--inverter-efficiency-curve', '10=96,50=97,100=80'],
             '--inverter-efficiency-curve: the fitted curve reaches 100% efficiency'),
            (['--irradiance', '500', '--inverter-efficiency', '0.96',
              '--inverter-efficiency-curve', CURVE],
             '--inverter-efficiency-curve: not allowed with --inverter-efficiency'),
        ]
        for args, message in cases:
            with self.subTest(args=args):
                p = run(SCRIPT, self.ARGS + args)
                self.assertEqual((p.returncode, p.stdout), (2, ''))
                self.assertIn(message, p.stderr)
                self.assertEqual(len(p.stderr.strip().splitlines()), 1, p.stderr)

    def test_required_options(self):
        p = run(SCRIPT, ['--irradiance', '500'])
        self.assertEqual(p.returncode, 2)
        self.assertIn('--latitude, --longitude, --pdc0', p.stderr)


if __name__ == '__main__':
    # sn_pvlib.py ignores warnings, as does this check except where
    # test_no_warnings_from_library looks for them
    unittest.main(warnings='ignore')
