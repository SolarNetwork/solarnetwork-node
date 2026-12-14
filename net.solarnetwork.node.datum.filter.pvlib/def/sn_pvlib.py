"""SolarNode's pvlib calculations: the POA irradiance and the expected power of a PV array.

The pv-expected-power.py command and the sn-pvlib-server.py server both use this
module, so they give the same results:

- ghi_to_poa(): the plane-of-array (POA) irradiance of a PV array from a global
  horizontal irradiance (GHI) reading, with the options and result keys of
  ghi-to-poa.py
- expected_power(): the expected DC and AC power of a PV array from an
  irradiance reading, and the values that went into it

Each takes its command's options as keyword arguments, by their argument names
(`ghi` for --irradiance and `transposition_model` for --transpose), and raises
InputError for an invalid value. ghi_to_poa_parser() and expected_power_parser()
parse the options from command arguments, and parse() turns them into keyword
arguments.

The expected power of an array at one moment:

1. The sun position at the site, and the sky irradiance: DNI and DHI from a GHI
   reading with the Erbs model, the same as ghi-to-poa.py except that DNI is
   capped at the extraterrestrial irradiance. Without a GHI reading, the sky
   irradiance comes from a POA reading instead: the GHI that reproduces the
   reading through the same Erbs and transposition models.
2. The array's POA irradiance: the POA reading when its sensor is in the array
   plane, otherwise transposed from the sky irradiance, the same as
   ghi-to-poa.py (fixed or single-axis tracker, monofacial or bifacial). A
   bifacial array's rear irradiance is a rear POA reading if there is one,
   weighted the same way as the modelled one.
3. The effective irradiance: the physical IAM model applied to the direct part
   of a transposed POA. A POA reading is taken as already effective, as a
   reference cell sees about the same angle-of-incidence losses as the modules.
4. The cell temperature, from a module temperature reading if there is one,
   otherwise from the air temperature and wind speed, with the SAPM model.
5. PVWatts DC power from the DC nameplate rating derated for age, with any
   low-light loss, less DC losses and any wiring loss, then the inverter
   model, which clips at the AC rating: PVWatts', or with an inverter
   efficiency curve pvlib's Sandia model fitted to it.

The POA irradiance is steps 1 and 2 from a GHI reading.
"""

import warnings

# SolarNode treats any output on a command's standard error as a failure, and
# the server's standard error goes to the system journal, so ignore warnings
# before importing the libraries that can raise them
warnings.simplefilter('ignore')

import argparse  # noqa: E402
import math  # noqa: E402
from datetime import date as Date  # noqa: E402

import numpy as np  # noqa: E402
import pandas as pd  # noqa: E402
from pvlib import iam, inverter, irradiance, pvsystem, temperature  # noqa: E402
from pvlib import tracking as pvtracking  # noqa: E402
from pvlib.bifacial import infinite_sheds  # noqa: E402
from pvlib.location import Location  # noqa: E402

# the transposition models of pvlib's irradiance.get_total_irradiance(), which
# takes them in any case
TRANSPOSITION_MODELS = ('isotropic', 'klucher', 'haydavies', 'reindl', 'king', 'perez',
                        'perez-driesse')

# transposition models supported by the infinite sheds bifacial model (see the
# `model` parameter at
# https://pvlib-python.readthedocs.io/en/v0.16.1/reference/generated/pvlib.bifacial.infinite_sheds.get_irradiance.html);
# any other model falls back to the first one in bifacial mode
BIFACIAL_MODELS = ('haydavies', 'isotropic')

# SAPM cell temperature model parameters, by racking type
RACKING_PARAMETERS = temperature.TEMPERATURE_MODEL_PARAMETERS['sapm']
DEFAULT_RACKING = 'open_rack_glass_polymer'

# PVWatts DC loss categories, in percent: the pvlib pvwatts_losses() defaults
# less 'availability' (3%), which is an annual allowance for outages rather
# than a loss at a moment the array is running
DEFAULT_LOSSES = {'soiling': 2, 'shading': 3, 'snow': 0, 'mismatch': 2,
                  'wiring': 2, 'connections': 0.5, 'lid': 1.5,
                  'nameplate_rating': 1, 'age': 0, 'availability': 0}

# the PVWatts inverter's nominal efficiency, without an inverter efficiency
# curve
DEFAULT_INVERTER_EFFICIENCY = 0.96

# an inverter efficiency curve needs a point for each coefficient of the
# quadratic fitted to it, and its efficiencies, in percent, from a minimum that
# no inverter is below at the loads datasheets give, which also rejects
# fractions given for percentages
MIN_CURVE_POINTS = 3
MIN_CURVE_EFFICIENCY = 50

# the highest irradiance reading accepted, in W/m^2; a reading below 0 (such as
# a pyranometer's night-time offset) is taken as 0
MAX_IRRADIANCE = 2000

# the GHI range searched, and the search step, when deriving the sky
# irradiance from a POA reading, in W/m^2
GHI_SEARCH_MAX = 1500
GHI_SEARCH_STEP = 1

# the irradiance_source result values: the array's POA irradiance is the POA
# reading, or transposed from the GHI reading, or transposed from the GHI that
# reproduces the POA reading; irradiance_source_back takes the same values for
# a bifacial array's rear irradiance, with 'poa' for the rear POA reading
SOURCE_POA = 'poa'
SOURCE_GHI = 'ghi'
SOURCE_GHI_FROM_POA = 'ghi_from_poa'


class InputError(ValueError):
    """An invalid option value."""


def check_range(opt: str, v, lo: float, hi: float, lo_exclusive=False):
    """Return `v` if it is None or a number in a range, otherwise raise InputError."""
    if v is not None and (not math.isfinite(v) or v > hi
                          or (v <= lo if lo_exclusive else v < lo)):
        raise InputError("%s: value '%s' not a number between %s%s and %s"
                         % (opt, v, lo, ' (exclusive)' if lo_exclusive else '', hi))
    return v


def check_finite(opt: str, v):
    """Return `v` if it is None or a finite number, otherwise raise InputError."""
    if v is not None and not math.isfinite(v):
        raise InputError("%s: value '%s' not a number" % (opt, v))
    return v


def irradiance_reading(opt: str, v):
    """Return an irradiance reading, with a value below 0 taken as 0."""
    if v is None:
        return None
    if not math.isfinite(v) or v > MAX_IRRADIANCE:
        raise InputError("%s: value '%s' not a number up to %s" % (opt, v, MAX_IRRADIANCE))
    return max(0.0, v)


def orientation(tilt: float, azimuth: float):
    """A (tilt, azimuth) orientation with a tilt from 0 to 90 and an azimuth
    from 0 to 360: a negative tilt is the same tilt facing the other way."""
    if tilt < 0:
        tilt, azimuth = -tilt, azimuth + 180
    return tilt, azimuth % 360


def site_location(latitude: float, longitude: float, altitude: float, zone: str) -> Location:
    """The site as a pvlib Location, or InputError for an unknown time zone."""
    try:
        return Location(latitude, longitude, tz=zone, altitude=altitude)
    except (KeyError, ValueError, OSError):
        # zoneinfo raises a KeyError for an unknown zone, a ValueError for an
        # invalid name, and on Python 3.11 an OSError for a directory name
        raise InputError("--zone: invalid time zone '%s'" % zone) from None


def local_times(date, zone: str) -> pd.DatetimeIndex:
    """A one-element index of a date in a time zone.

    A date without a UTC offset is a local time in the zone, and a time
    repeated when daylight saving time ends is taken as the standard time one;
    a date with an offset is converted to the zone. No date is the current
    time.
    """
    if date is None:
        ts = pd.Timestamp.now(tz=zone).floor('s')
    else:
        try:
            ts = pd.Timestamp(date)
        except (ValueError, OverflowError):
            ts = pd.NaT
        if ts is pd.NaT:
            raise InputError("--date: invalid date '%s', must be like YYYY-MM-DDTHH:mm:ss" % date)
        if ts.tzinfo is None:
            ts = ts.tz_localize(zone, ambiguous=False, nonexistent='shift_forward')
        else:
            ts = ts.tz_convert(zone)
    return pd.DatetimeIndex([ts])


def decompose(ghi, zenith: float, when: pd.Timestamp, dni_extra: float,
              min_cos_zenith: float, max_zenith: float):
    """(DNI, DHI) arrays from an array of GHI values, with the Erbs model.

    A GHI reading that is impossible for the sun position (such as with a wrong
    time zone) gives a DNI above the extraterrestrial irradiance, and then a
    negative sky diffuse irradiance on a tilted plane. So DNI is capped at the
    extraterrestrial irradiance, with the rest of the GHI taken as diffuse.
    This is the only difference from ghi-to-poa.py's irradiance model.
    """
    ghi = np.asarray(ghi, dtype=float)
    # the timestamp, not its day of year: pvlib takes the day of year in UTC
    erbs = irradiance.erbs(ghi=ghi, zenith=zenith, datetime_or_doy=when,
                           min_cos_zenith=min_cos_zenith, max_zenith=max_zenith)
    dni = np.asarray(erbs['dni'], dtype=float)
    dhi = np.asarray(erbs['dhi'], dtype=float)
    capped = dni > dni_extra
    if np.any(capped):
        dni = np.where(capped, dni_extra, dni)
        dhi = np.where(capped, ghi - dni * np.cos(np.radians(zenith)), dhi)
    return dni, dhi


def plane_poa(surface_tilt, surface_azimuth, solar_position, ghi, dni, dhi, dni_extra,
              albedo: float, model: str):
    """The POA irradiance components of a plane, from the sky irradiance."""
    return irradiance.get_total_irradiance(
        surface_tilt=surface_tilt,
        surface_azimuth=surface_azimuth,
        solar_zenith=solar_position['apparent_zenith'],
        solar_azimuth=solar_position['azimuth'],
        dni=dni,
        ghi=ghi,
        dhi=dhi,
        dni_extra=dni_extra,
        albedo=albedo,
        model=model)


def json_values(result: dict) -> dict:
    """`result` with numpy values as Python ones, and any non-finite number as
    0, as JSON has no NaN or Infinity."""
    for k, v in result.items():
        if isinstance(v, (bool, np.bool_)):
            result[k] = bool(v)
        elif not isinstance(v, str):
            v = float(v)
            result[k] = v if math.isfinite(v) else 0.0
    return result


class PvArray:
    """A PV array at a site, at one moment: the options of ghi_to_poa() and
    expected_power() that describe the site, the array and the irradiance
    models, checked, with the sun position and the array's orientation then.

    The arguments are the commands' options by their argument names, and the
    defaults are theirs. Raises InputError for an invalid value.
    """

    def __init__(self, *,
                 latitude: float,
                 longitude: float,
                 altitude=0.0,
                 zone='UTC',
                 date=None,
                 array_tilt=0.0,
                 array_azimuth=0.0,
                 min_cos_zenith=None,
                 max_zenith=None,
                 transposition_model='haydavies',
                 tracking=False,
                 axis_tilt=0.0,
                 axis_azimuth=0.0,
                 max_angle=90.0,
                 backtrack=False,
                 gcr=2.0/7.0,
                 albedo=None,
                 bifacial=False,
                 bifaciality=0.8,
                 height=1.5,
                 pitch=5.0,
                 shade_factor=-0.02,
                 transmission_factor=0.0):
        check_range('--latitude', latitude, -90, 90)
        check_range('--longitude', longitude, -180, 180)
        check_finite('--altitude', altitude)
        check_range('--array-tilt', array_tilt, -90, 90)
        check_finite('--array-azimuth', array_azimuth)
        check_finite('--min-cos-zenith', min_cos_zenith)
        check_finite('--max-zenith', max_zenith)
        if transposition_model.lower() not in TRANSPOSITION_MODELS:
            raise InputError("--transpose: invalid value '%s', must be one of %s"
                             % (transposition_model, ', '.join(TRANSPOSITION_MODELS)))
        check_range('--axis-tilt', axis_tilt, 0, 90)
        check_range('--axis-azimuth', axis_azimuth, 0, 360)
        check_range('--max-angle', max_angle, 0, 180, lo_exclusive=True)
        check_range('--gcr', gcr, 0, 1, lo_exclusive=True)
        check_range('--albedo', albedo, 0, 1)
        check_range('--bifaciality', bifaciality, 0, 1)
        check_range('--height', height, 0, 100, lo_exclusive=True)
        check_range('--pitch', pitch, 0, 1000, lo_exclusive=True)
        check_range('--shade-factor', shade_factor, -1, 0)
        check_range('--transmission-factor', transmission_factor, -1, 0)

        array_tilt, array_azimuth = orientation(array_tilt, array_azimuth)
        if bifacial:
            # infinite sheds memory/time grows with height/pitch
            if height / pitch > 10:
                raise InputError('--height: value %s more than 10 times --pitch %s'
                                 % (height, pitch))
            # the lower module edge must be above ground at the steepest tilt; a
            # tracker can rotate up to max_angle, which is steepest at 90
            tilt = min(max_angle, 90) if tracking else array_tilt
            drop = gcr * pitch / 2 * abs(math.sin(math.radians(tilt)))
            if height <= drop or math.isclose(height, drop):
                raise InputError('--height: value %s not above lower module edge drop %s '
                                 '(--gcr %s, --pitch %s, tilt %s)'
                                 % (height, round(drop, 4), gcr, pitch, tilt))
            # infinite sheds assumes a horizontal tracker axis on level ground
            if tracking and axis_tilt != 0:
                raise InputError('--axis-tilt: value %s not supported in bifacial mode, '
                                 'must be 0' % axis_tilt)

        self.zone = zone
        self.array_tilt = array_tilt
        self.array_azimuth = array_azimuth
        self.min_cos_zenith = 0.065 if min_cos_zenith is None else min_cos_zenith
        self.max_zenith = 87 if max_zenith is None else max_zenith
        self.transposition_model = transposition_model
        # infinite sheds supports only some transposition models, so fall back
        # to haydavies for the others
        self.bifacial_model = (transposition_model if transposition_model in BIFACIAL_MODELS
                               else BIFACIAL_MODELS[0])
        # the albedo option, and the albedo used
        self.albedo = albedo
        self.albedo_value = 0.25 if albedo is None else albedo
        self.tracking = tracking
        self.gcr = gcr
        self.bifacial = bifacial
        self.bifaciality = bifaciality
        self.height = height
        self.pitch = pitch
        self.shade_factor = shade_factor
        self.transmission_factor = transmission_factor

        location = site_location(latitude, longitude, altitude, zone)
        self.times = local_times(date, zone)
        # the date option, or the current time
        self.date = self.times[0].isoformat() if date is None else date
        self.solar_position = location.get_solarposition(times=self.times)
        self.dni_extra = irradiance.get_extra_radiation(self.times)

        # pvlib's single-axis tracker angles, for a tracker
        self.tracker = None
        if tracking:
            # single-axis tracker: derive the panel orientation from the sun
            # position; sun below the horizon produces NaN, fall back to flat;
            # the sun angles are positional as pvlib 0.13.1 renamed
            # apparent_azimuth to solar_azimuth
            self.tracker = pvtracking.singleaxis(
                self.solar_position['apparent_zenith'],
                self.solar_position['azimuth'],
                axis_tilt=axis_tilt,
                axis_azimuth=axis_azimuth,
                max_angle=max_angle,
                backtrack=backtrack,
                gcr=gcr).fillna(0)
            self.surface_tilt = self.tracker['surface_tilt']
            self.surface_azimuth = self.tracker['surface_azimuth']
        else:
            self.surface_tilt = pd.Series(array_tilt, index=self.times)
            self.surface_azimuth = pd.Series(array_azimuth, index=self.times)

    def sky_irradiance(self, ghi: float) -> pd.DataFrame:
        """The sky irradiance (ghi, dni and dhi columns) for a GHI value."""
        dni, dhi = decompose([ghi], self.solar_position['apparent_zenith'].iloc[0],
                             self.times[0], self.dni_extra.iloc[0], self.min_cos_zenith,
                             self.max_zenith)
        return pd.DataFrame({'ghi': [ghi], 'dni': dni, 'dhi': dhi}, index=self.times)

    def sky_from_poa(self, poa: float, surface_tilt: float,
                     surface_azimuth: float) -> pd.DataFrame:
        """The sky irradiance that reproduces a POA reading of a plane.

        pvlib's irradiance.gti_dirint() is the published method for this, but
        for a single time its delta-kt' stability index is always NaN, and
        without it some readings do not converge. Instead this searches the GHI
        range for the lowest GHI whose POA, through the Erbs and transposition
        models, reaches the reading, interpolating between search steps. It is
        the lowest because the POA of a plane facing away from the sun can reach
        the same value at two GHI values. A reading above every POA in the range
        takes the GHI of the highest one.
        """
        ghi = 0.0
        if poa > 0:
            zenith = self.solar_position['apparent_zenith'].iloc[0]
            sun = {'apparent_zenith': zenith, 'azimuth': self.solar_position['azimuth'].iloc[0]}
            grid = np.arange(0, GHI_SEARCH_MAX + GHI_SEARCH_STEP, GHI_SEARCH_STEP, dtype=float)
            dni, dhi = decompose(grid, zenith, self.times[0], self.dni_extra.iloc[0],
                                 self.min_cos_zenith, self.max_zenith)
            grid_poa = np.asarray(plane_poa(surface_tilt, surface_azimuth, sun, grid, dni, dhi,
                                            self.dni_extra.iloc[0], self.albedo_value,
                                            self.transposition_model)['poa_global'])
            reached = np.flatnonzero(grid_poa >= poa)
            if len(reached) < 1:
                ghi = float(grid[np.argmax(grid_poa)])
            else:
                # the POA at GHI 0 is 0, below the reading, so i >= 1
                i = max(1, reached[0])
                ghi = float(np.interp(poa, grid_poa[i - 1:i + 1], grid[i - 1:i + 1]))
        return self.sky_irradiance(ghi)

    def transpose(self, sky: pd.DataFrame) -> pd.DataFrame:
        """The array's POA irradiance components from the sky irradiance.

        For a bifacial array these are the keys of ghi-to-poa.py: poa_global is
        the effective total (front plus rear weighted by bifaciality, shade and
        transmission factors), the component keys describe the front surface,
        and poa_front, poa_back and shaded_fraction_front are added.
        """
        if not self.bifacial:
            return plane_poa(self.surface_tilt, self.surface_azimuth, self.solar_position,
                             sky['ghi'], sky['dni'], sky['dhi'], self.dni_extra,
                             self.albedo_value, self.transposition_model)
        # infinite sheds: front and rear irradiance of interior rows, including
        # row-to-row shading and restricted sky/ground views
        sheds = infinite_sheds.get_irradiance(
            surface_tilt=self.surface_tilt,
            surface_azimuth=self.surface_azimuth,
            solar_zenith=self.solar_position['apparent_zenith'],
            solar_azimuth=self.solar_position['azimuth'],
            gcr=self.gcr,
            height=self.height,
            pitch=self.pitch,
            ghi=sky['ghi'],
            dhi=sky['dhi'],
            dni=sky['dni'],
            albedo=self.albedo_value,
            model=self.bifacial_model,
            dni_extra=self.dni_extra,
            bifaciality=self.bifaciality,
            shade_factor=self.shade_factor,
            transmission_factor=self.transmission_factor)
        return pd.DataFrame({
            'poa_global': sheds['poa_global'],
            'poa_direct': sheds['poa_front_direct'],
            'poa_diffuse': sheds['poa_front_diffuse'],
            'poa_sky_diffuse': sheds['poa_front_sky_diffuse'],
            'poa_ground_diffuse': sheds['poa_front_ground_diffuse'],
            'poa_front': sheds['poa_front'],
            'poa_back': sheds['poa_back'],
            'shaded_fraction_front': sheds['shaded_fraction_front'],
        })

    def sun_values(self) -> dict:
        """The sun position result keys, and the Erbs options used."""
        return {'zenith': self.solar_position['apparent_zenith'].iloc[0],
                'azimuth': self.solar_position['azimuth'].iloc[0],
                'min_cos_zenith': self.min_cos_zenith,
                'max_zenith': self.max_zenith}

    def rear_weight(self) -> float:
        """The weight of the rear irradiance in a bifacial array's effective
        total, as infinite sheds weights its poa_back: the bifaciality, and the
        shade and transmission factors."""
        return self.bifaciality * (1 + self.shade_factor) * (1 + self.transmission_factor)

    def bifacial_values(self) -> dict:
        """The bifacial options used, as result keys."""
        return {'bifaciality': self.bifaciality,
                'gcr': self.gcr,
                'height': self.height,
                'pitch': self.pitch,
                'shade_factor': self.shade_factor,
                'transmission_factor': self.transmission_factor,
                'transposition_model': self.bifacial_model,
                }


def ghi_to_poa(*, ghi: float, **options) -> dict:
    """The POA irradiance of a PV array from a GHI reading, with the result keys
    of ghi-to-poa.py.

    The arguments are ghi-to-poa.py's options by their argument names: `ghi`
    for --irradiance, and the others PvArray's.

    The values agree with ghi-to-poa.py's for every plausible reading, but
    these inputs differ:

    - a local time repeated when daylight saving time ends is taken as the
      standard time one, and a local time it skips is moved forward, where
      ghi-to-poa.py fails
    - a GHI below 0 is taken as 0, where ghi-to-poa.py gives a negative POA
    - DNI is capped at the extraterrestrial irradiance (see decompose())
    - a negative tilt is the same tilt facing the other way with every
      transposition model, where ghi-to-poa.py's Perez model gives another POA
    - these raise InputError, where ghi-to-poa.py calculates: a missing
      latitude, longitude or GHI (it takes 0), a GHI above 2000 W/m^2, a
      latitude, longitude or tilt out of range, a number that is not finite,
      and an unknown transposition model in bifacial mode (it uses haydavies)
    - with no date this is the current time, where ghi-to-poa.py takes the
      current UTC time as a local time
    """
    ghi = irradiance_reading('--irradiance', ghi)
    array = PvArray(**options)
    sky = array.sky_irradiance(ghi)
    poa = array.transpose(sky)

    result = {'date': array.date, 'zone': array.zone}
    result.update({k: sky[k].iloc[0] for k in ('ghi', 'dni', 'dhi')})
    result.update(array.sun_values())
    result.update({k: poa[k].iloc[0] for k in poa})
    if array.tracker is not None:
        # the tracker's angle of incidence, 0 at night as ghi-to-poa.py's
        result.update({k: array.tracker[k].iloc[0]
                       for k in ('tracker_theta', 'aoi', 'surface_tilt', 'surface_azimuth')})
    if array.albedo is not None:
        result['albedo'] = array.albedo
    if array.bifacial:
        result.update(array.bifacial_values())
    return json_values(result)


def inverter_curve_parameters(curve, pdc0: float, ac_rating=None) -> dict:
    """pvlib Sandia inverter model parameters fitted to an inverter efficiency
    curve, for --inverter-efficiency-curve.

    `curve` is (load, efficiency) pairs, in percent: the inverter's efficiency
    at its nominal DC voltage, at a load as a percentage of its AC rating, as a
    datasheet gives it. The fit is that of pvlib's fit_sandia() at each DC
    voltage, here at the one: a quadratic of the AC power in the DC power, in
    units of the AC rating, through the points, with the DC power where it
    starts (Pso) and where it reaches the AC rating (Pdco). The parameters do
    not vary with the DC voltage (C1 to C3 are 0). The AC rating is
    `ac_rating`, or without it that with a DC input of `pdc0` at full output,
    as the PVWatts inverter is sized to the array.

    Raises InputError for fewer than MIN_CURVE_POINTS points, a load or an
    efficiency out of range, a load given twice, or a curve the quadratic does
    not fit: one it never takes to the AC rating, or takes to 100% efficiency.
    """
    opt = '--inverter-efficiency-curve'
    if len(curve) < MIN_CURVE_POINTS:
        raise InputError('%s: at least %d load=efficiency pairs are required'
                         % (opt, MIN_CURVE_POINTS))
    loads = set()
    for load, efficiency in curve:
        if not 0 < load <= 100:
            raise InputError("%s: load '%s' not a number between 0 (exclusive) and 100"
                             % (opt, load))
        if not MIN_CURVE_EFFICIENCY <= efficiency < 100:
            raise InputError("%s: efficiency '%s' not a number between %s and 100 (exclusive)"
                             % (opt, efficiency, MIN_CURVE_EFFICIENCY))
        if load in loads:
            raise InputError("%s: load '%s' given more than once" % (opt, load))
        loads.add(load)

    # in units of the AC rating, the AC output at each point and the DC input
    # for it
    p_ac = np.array([load for load, _ in curve]) / 100
    p_dc = p_ac / (np.array([efficiency for _, efficiency in curve]) / 100)
    c, b, a = np.polynomial.polynomial.polyfit(p_dc, p_ac, 2)
    if c > 0:
        # AC output with no DC input: fit through 0 instead, for an inverter
        # that starts at once
        b, a = np.linalg.lstsq(np.column_stack((p_dc, p_dc ** 2)), p_ac, rcond=None)[0]
        c = 0.0

    def rising_root(k):
        # the root of a x^2 + b x + k where the quadratic rises: fit_sandia()'s
        # (-b + sqrt(b^2 - 4ak)) / 2a, in a form that holds as a tends to 0
        d = b * b - 4 * a * k
        if d < 0 or b + math.sqrt(d) <= 0:
            raise InputError('%s: the curve does not fit the Sandia inverter model' % opt)
        return -2 * k / (b + math.sqrt(d))

    pso = rising_root(c) if c < 0 else 0.0
    pdco = rising_root(c - 1)
    # the quadratic rises from Pso to Pdco, and its efficiency there,
    # a x + b + c / x, must stay below 100%
    x = np.linspace(pso, pdco, 1001)[1:]
    if np.max(a * x + b + c / x) >= 1:
        raise InputError('%s: the fitted curve reaches 100%% efficiency' % opt)

    paco = pdc0 / pdco if ac_rating is None else ac_rating
    return {'Paco': paco, 'Pdco': pdco * paco, 'Vdco': 1.0, 'Pso': pso * paco,
            'C0': a / paco, 'C1': 0.0, 'C2': 0.0, 'C3': 0.0, 'Pnt': 0.0}


def expected_power(*,
                   pdc0: float,
                   ghi=None,
                   poa=None,
                   poa_sensor_tilt=None,
                   poa_sensor_azimuth=None,
                   poa_back=None,
                   gamma_pdc=-0.004,
                   racking=DEFAULT_RACKING,
                   install_date=None,
                   degradation_rate=0.005,
                   ac_rating=None,
                   inverter_efficiency=None,
                   inverter_efficiency_curve=None,
                   loss_percent=None,
                   loss_low_light_percent=None,
                   loss_wiring_percent=None,
                   temp_air=None,
                   wind_speed=None,
                   temp_module=None,
                   **options) -> dict:
    """The expected power of a PV array, and the values that went into it.

    The arguments are pv-expected-power.py's options by their argument names:
    `ghi` for --irradiance, those named here, and the others PvArray's (with
    `transposition_model` for --transpose). `inverter_efficiency_curve` is
    (load, efficiency) pairs, as efficiency_curve() parses them, and replaces
    `inverter_efficiency`.

    Raises InputError for an invalid argument value.
    """
    check_range('--pdc0', pdc0, 0, 1e9, lo_exclusive=True)
    if ghi is None and poa is None:
        raise InputError('--irradiance or --poa is required')
    ghi = irradiance_reading('--irradiance', ghi)
    poa = irradiance_reading('--poa', poa)
    check_range('--poa-sensor-tilt', poa_sensor_tilt, -90, 90)
    check_finite('--poa-sensor-azimuth', poa_sensor_azimuth)
    poa_back = irradiance_reading('--poa-back', poa_back)
    check_range('--gamma-pdc', gamma_pdc, -0.02, 0)
    if racking not in RACKING_PARAMETERS:
        raise InputError("--racking: invalid value '%s', must be one of %s"
                         % (racking, ', '.join(RACKING_PARAMETERS)))
    check_range('--degradation-rate', degradation_rate, 0, 0.1)
    check_range('--ac-rating', ac_rating, 0, 1e9, lo_exclusive=True)
    check_range('--inverter-efficiency', inverter_efficiency, 0, 1, lo_exclusive=True)
    inverter_curve = None
    if inverter_efficiency_curve is not None:
        if inverter_efficiency is not None:
            raise InputError('--inverter-efficiency-curve: not allowed with --inverter-efficiency')
        inverter_curve = inverter_curve_parameters(inverter_efficiency_curve, pdc0, ac_rating)
    elif inverter_efficiency is None:
        inverter_efficiency = DEFAULT_INVERTER_EFFICIENCY
    check_range('--loss-percent', loss_percent, 0, 100)
    check_range('--loss-low-light-percent', loss_low_light_percent, 0, 20)
    check_range('--loss-wiring-percent', loss_wiring_percent, 0, 20)
    check_range('--temp-air', temp_air, -60, 70)
    check_range('--wind-speed', wind_speed, 0, 100)
    check_range('--temp-module', temp_module, -60, 120)
    install_date = (Date.fromisoformat(install_date) if isinstance(install_date, str)
                    else install_date)

    array = PvArray(**options)
    times = array.times
    solar_position = array.solar_position
    surface_tilt = array.surface_tilt
    surface_azimuth = array.surface_azimuth

    # a POA sensor with a fixed orientation other than the array's is not in
    # the array plane; one without an orientation is (on a tracker, too)
    sensor_in_plane = True
    if poa is not None and (poa_sensor_tilt is not None or poa_sensor_azimuth is not None):
        sensor_tilt, sensor_azimuth = orientation(
            array.array_tilt if poa_sensor_tilt is None else poa_sensor_tilt,
            array.array_azimuth if poa_sensor_azimuth is None else poa_sensor_azimuth)
        sensor_in_plane = not array.tracking and math.isclose(sensor_tilt, array.array_tilt) and (
            sensor_tilt == 0 or math.isclose(sensor_azimuth, array.array_azimuth))

    # the POA reading is the array's front irradiance when its sensor is in the
    # array plane, and a rear POA reading is a bifacial array's rear irradiance
    poa_in_plane = poa is not None and sensor_in_plane
    rear_reading = array.bifacial and poa_back is not None
    rear_modelled = array.bifacial and not rear_reading

    # the sky irradiance: from GHI if there is a reading, otherwise from the POA
    # reading when needed (to transpose to the array, or to model the rear side
    # of a bifacial array)
    sky = None
    sky_source = None
    if ghi is not None:
        sky = array.sky_irradiance(ghi)
        sky_source = SOURCE_GHI
    elif not sensor_in_plane or rear_modelled:
        if sensor_in_plane:
            sensor_tilt, sensor_azimuth = surface_tilt.iloc[0], surface_azimuth.iloc[0]
        sky = array.sky_from_poa(poa, sensor_tilt, sensor_azimuth)
        sky_source = SOURCE_GHI_FROM_POA

    aoi = irradiance.aoi(surface_tilt, surface_azimuth,
                         solar_position['apparent_zenith'], solar_position['azimuth'])

    # the transposed POA irradiance, for the array's front or the modelled rear
    poa_components = None
    if not poa_in_plane or rear_modelled:
        poa_components = array.transpose(sky)
    # the rear irradiance, weighted by bifaciality, shade and transmission factors
    rear = 0.0
    if rear_reading:
        rear = poa_back * array.rear_weight()
    elif rear_modelled:
        rear = (poa_components['poa_global'] - poa_components['poa_front']).iloc[0]

    if poa_in_plane:
        irradiance_source = SOURCE_POA
        poa_values = {'poa_global': poa + rear}
        if array.bifacial:
            poa_values['poa_front'] = poa
            poa_values['poa_back'] = (poa_back if rear_reading
                                      else poa_components['poa_back'].iloc[0])
        effective_irradiance = poa + rear
    else:
        irradiance_source = sky_source
        poa_values = {k: poa_components[k].iloc[0] for k in poa_components}
        if rear_reading:
            poa_values['poa_global'] = poa_values['poa_front'] + rear
            poa_values['poa_back'] = poa_back
        effective_irradiance = (poa_values['poa_direct'] * iam.physical(aoi.iloc[0])
                                + poa_values['poa_diffuse'] + rear)
    poa_global = poa_values['poa_global']

    racking_parameters = RACKING_PARAMETERS[racking]
    temp_air = 20.0 if temp_air is None else temp_air
    wind_speed = 1.0 if wind_speed is None else wind_speed
    if temp_module is not None:
        temp_cell = temperature.sapm_cell_from_module(
            module_temperature=temp_module,
            poa_global=poa_global,
            deltaT=racking_parameters['deltaT'])
    else:
        temp_cell = temperature.sapm_cell(
            poa_global=poa_global,
            temp_air=temp_air,
            wind_speed=wind_speed,
            a=racking_parameters['a'],
            b=racking_parameters['b'],
            deltaT=racking_parameters['deltaT'])

    age = 0.0
    if install_date is not None:
        age = max(0.0, (times[0].date() - install_date).days / 365.25)
    degradation_factor = (1 - degradation_rate) ** age
    if loss_percent is None:
        loss_percent = pvsystem.pvwatts_losses(**DEFAULT_LOSSES)
    # the low-light loss is Marion's adjustment, with k the shortfall at 200
    # W/m^2 as a fraction of the DC rating, and none at 1000 W/m^2 and above
    low_light = {}
    if loss_low_light_percent is not None:
        low_light = {'k': 0.2 * loss_low_light_percent / 100, 'cap_adjustment': True}
    p_dc = pvsystem.pvwatts_dc(
        effective_irradiance=effective_irradiance,
        temp_cell=temp_cell,
        pdc0=pdc0 * degradation_factor,
        gamma_pdc=gamma_pdc,
        **low_light) * (100 - loss_percent) / 100
    # the wiring loss is resistive (I^2 R), so as a fraction of the power it
    # grows with the power, from the given percent at the DC rating
    if loss_wiring_percent is not None:
        p_dc = max(0.0, p_dc * (1 - loss_wiring_percent / 100 * p_dc / pdc0))

    if inverter_curve is not None:
        # the Sandia model's quadratic can fall again past its peak, where the
        # inverter holds its AC rating, and below its start power the model
        # gives -Pnt, here -0.0
        pac0 = inverter_curve['Paco']
        p_ac = (pac0 if p_dc >= inverter_curve['Pdco']
                else max(0.0, float(inverter.sandia(inverter_curve['Vdco'], p_dc,
                                                    inverter_curve))))
    else:
        # the PVWatts inverter's pdc0 is its DC input limit, and its AC limit
        # is that times the nominal efficiency, which falls at low power along
        # a fixed curve; without an AC rating the inverter is sized to the
        # array's DC nameplate rating
        inverter_pdc0 = pdc0 if ac_rating is None else ac_rating / inverter_efficiency
        pac0 = inverter_efficiency * inverter_pdc0
        p_ac = float(inverter.pvwatts(pdc=p_dc, pdc0=inverter_pdc0,
                                      eta_inv_nom=inverter_efficiency))

    result = {'date': array.date,
              'zone': array.zone,
              'irradiance_source': irradiance_source}
    if array.bifacial:
        result['irradiance_source_back'] = SOURCE_POA if rear_reading else sky_source
    if sky is not None:
        result.update({k: sky[k].iloc[0] for k in ('ghi', 'dni', 'dhi')})
    result.update(array.sun_values())
    result.update(poa_values)
    if array.tracker is not None:
        result['tracker_theta'] = array.tracker['tracker_theta'].iloc[0]
    result.update({'aoi': aoi.iloc[0],
                   'surface_tilt': surface_tilt.iloc[0],
                   'surface_azimuth': surface_azimuth.iloc[0]})
    if array.albedo is not None:
        result['albedo'] = array.albedo
    if array.bifacial:
        result.update(array.bifacial_values())
    result.update({'effective_irradiance': effective_irradiance,
                   'temp_air': temp_air,
                   'wind_speed': wind_speed})
    if temp_module is not None:
        result['temp_module'] = temp_module
    result.update({'temp_cell': temp_cell,
                   'pdc0': pdc0,
                   'age': age,
                   'degradation_factor': degradation_factor,
                   'loss_percent': loss_percent})
    if loss_low_light_percent is not None:
        result['loss_low_light_percent'] = loss_low_light_percent
    if loss_wiring_percent is not None:
        result['loss_wiring_percent'] = loss_wiring_percent
    result.update({'p_dc': p_dc,
                   'pac0': pac0,
                   'p_ac': p_ac,
                   'clipping': p_ac > 0 and p_ac >= pac0,
                   })
    return json_values(result)


def boolean(s: str) -> bool:
    v = s.strip().lower()
    if v in ('true', '1', 'yes', 'y'):
        return True
    if v in ('false', '0', 'no', 'n'):
        return False
    raise argparse.ArgumentTypeError("invalid boolean value '%s'" % s)


def iso_date(s: str) -> Date:
    try:
        return Date.fromisoformat(s)
    except ValueError:
        raise argparse.ArgumentTypeError("invalid date '%s', must be like YYYY-MM-DD" % s)


def efficiency_curve(s: str) -> list:
    """The (load, efficiency) pairs of an --inverter-efficiency-curve value, in
    the "map list" format of SolarNode settings, like '10=96.2, 20=97.6'."""
    curve = []
    for pair in s.split(','):
        if pair.strip():
            load, _, efficiency = pair.partition('=')
            try:
                curve.append((float(load), float(efficiency)))
            except ValueError:
                raise argparse.ArgumentTypeError("invalid load=efficiency pair '%s'"
                                                 % pair.strip())
    return curve


class ArgumentParser(argparse.ArgumentParser):
    """An argument parser that raises InputError with the message alone, without
    the usage text: the command prints it as one line of standard error, which
    SolarNode includes in its log message, and the server returns it."""

    def error(self, message):
        raise InputError(message)


def add_location_options(p: argparse.ArgumentParser):
    g = p.add_argument_group('location and time')
    a = g.add_argument
    a('--latitude', type=float, required=True, help='decimal latitude')
    a('--longitude', type=float, required=True, help='decimal longitude')
    a('--altitude', type=float, help='elevation above sea level, in meters (default 0)')
    a('--zone', help='time zone, like Pacific/Auckland (default UTC)')
    a('--date', help='date, like YYYY-MM-DDTHH:mm:ss, local to --zone unless it has a UTC '
                     'offset (default now)')


def add_orientation_options(p: argparse.ArgumentParser, poa_sensor: bool):
    g = p.add_argument_group('array orientation')
    a = g.add_argument
    a('--array-tilt', type=float,
      help='array tilt angle from horizontal, in degrees, -90 to 90; a negative tilt '
           'faces the other way (default 0)')
    a('--array-azimuth', type=float,
      help='array angle clockwise from north, in degrees (default 0)')
    if poa_sensor:
        a('--poa-sensor-tilt', type=float,
          help='tilt of a --poa sensor that is not in the array plane, in degrees, -90 to '
               '90 (default --array-tilt)')
        a('--poa-sensor-azimuth', type=float,
          help='angle of a --poa sensor that is not in the array plane, clockwise from '
               'north, in degrees (default --array-azimuth)')
    a('--tracking', type=boolean,
      help="'true' to model a single-axis tracker, in which case --array-tilt and "
           "--array-azimuth are ignored (default false)")
    a('--axis-tilt', type=float,
      help='tracker axis tilt angle from horizontal, in degrees, 0 to 90; must be 0 in '
           'bifacial mode (default 0)')
    a('--axis-azimuth', type=float,
      help='tracker axis angle clockwise from north, in degrees, 0 to 360 (default 0)')
    a('--max-angle', type=float,
      help='maximum tracker rotation angle from horizontal, in degrees, 0 exclusive to '
           '180 (default 90)')
    a('--backtrack', type=boolean,
      help="'true' to enable tracker backtracking, using --gcr (default false)")
    a('--gcr', type=float,
      help='ground coverage ratio, used for backtracking and bifacial mode, 0 exclusive '
           'to 1 (default 0.2857)')


def add_model_options(p: argparse.ArgumentParser):
    g = p.add_argument_group('irradiance models')
    a = g.add_argument
    a('--transpose', dest='transposition_model',
      help='transposition model, one of %s; bifacial mode supports only %s, and uses %s '
           'for the others (default haydavies)'
           % (', '.join(TRANSPOSITION_MODELS), ' and '.join(BIFACIAL_MODELS),
              BIFACIAL_MODELS[0]))
    a('--min-cos-zenith', type=float,
      help='minimum cos(zenith) when calculating global clearness index (default 0.065)')
    a('--max-zenith', type=float, help='maximum zenith in DNI calculation (default 87)')
    a('--albedo', type=float, help='ground albedo, 0 to 1 (default 0.25)')


def add_bifacial_options(p: argparse.ArgumentParser):
    g = p.add_argument_group('bifacial')
    a = g.add_argument
    a('--bifacial', type=boolean,
      help="'true' to model bifacial modules with infinite sheds (default false)")
    a('--bifaciality', type=float,
      help='ratio of rear to front module efficiency, 0 to 1 (default 0.8)')
    a('--height', type=float,
      help='height of the row centre above ground, same units as --pitch, 0 exclusive '
           'to 100 (default 1.5)')
    a('--pitch', type=float,
      help='distance between rows, same units as --height, 0 exclusive to 1000 '
           '(default 5)')
    a('--shade-factor', type=float,
      help='fraction of rear irradiance lost to shading by racking, -1 to 0 '
           '(default -0.02)')
    a('--transmission-factor', type=float,
      help='fraction of rear irradiance lost by transmission through the module, -1 to 0 '
           '(default 0)')


def ghi_to_poa_parser() -> argparse.ArgumentParser:
    """The options of ghi_to_poa(): those of ghi-to-poa.py."""
    p = ArgumentParser(
        description='Calculate the POA irradiance of a PV array from a GHI irradiance '
                    'reading, using pvlib. Prints a JSON object.')
    add_location_options(p)
    g = p.add_argument_group('readings')
    g.add_argument('--irradiance', dest='ghi', type=float, required=True,
                   help='GHI irradiance, in W/m^2')
    add_orientation_options(p, poa_sensor=False)
    add_model_options(p)
    add_bifacial_options(p)
    return p


def expected_power_parser() -> argparse.ArgumentParser:
    """The options of expected_power(): those of pv-expected-power.py."""
    p = ArgumentParser(
        description='Calculate the expected power of a PV array from an irradiance reading, '
                    'using pvlib. Prints a JSON object.')
    add_location_options(p)

    g = p.add_argument_group('readings')
    a = g.add_argument
    a('--irradiance', dest='ghi', type=float,
      help='GHI irradiance, in W/m^2; --irradiance or --poa is required')
    a('--poa', type=float,
      help='POA irradiance, in W/m^2, from a sensor in the array plane unless '
           '--poa-sensor-tilt or --poa-sensor-azimuth is given; a sensor not in the '
           'array plane is used only without --irradiance')
    a('--poa-back', type=float,
      help='rear POA irradiance, in W/m^2, from a sensor on the back of the array facing '
           'the same way as the rear of the modules; used in bifacial mode in place of the '
           'modelled rear irradiance, and weighted the same way, by --bifaciality, '
           '--shade-factor and --transmission-factor')
    a('--temp-air', type=float, help='air temperature, in degrees C (default 20)')
    a('--wind-speed', type=float, help='wind speed, in m/s (default 1)')
    a('--temp-module', type=float,
      help='module back-surface temperature, in degrees C; when given --temp-air and '
           '--wind-speed are not used')

    add_orientation_options(p, poa_sensor=True)
    add_model_options(p)
    add_bifacial_options(p)

    g = p.add_argument_group('modules and inverter')
    a = g.add_argument
    a('--pdc0', type=float, required=True,
      help='DC nameplate rating of the array, in W')
    a('--gamma-pdc', type=float,
      help='power temperature coefficient, in 1/C, -0.02 to 0, like -0.0035 for '
           '-0.35%%/C (default -0.004)')
    a('--racking', choices=tuple(RACKING_PARAMETERS),
      help='racking type, for the SAPM cell temperature model (default %s)'
           % DEFAULT_RACKING)
    a('--install-date', type=iso_date,
      help='install date, like YYYY-MM-DD, to derate the DC rating for age '
           '(default no derating)')
    a('--degradation-rate', type=float,
      help='annual degradation of the DC rating, as a fraction, 0 to 0.1 (default 0.005)')
    # the help is formatted with str.format() as argparse %-formats it, too
    a('--loss-percent', type=float,
      help='DC losses, in percent, 0 to 100 (default {:.2f}: the PVWatts defaults less '
           'availability, including {:g}%% for wiring; {:.2f} without it, to use with '
           '--loss-wiring-percent)'.format(
               pvsystem.pvwatts_losses(**DEFAULT_LOSSES), DEFAULT_LOSSES['wiring'],
               pvsystem.pvwatts_losses(**dict(DEFAULT_LOSSES, wiring=0))))
    a('--loss-low-light-percent', type=float,
      help='low-light loss: how much lower the module efficiency is at 200 W/m^2 than at '
           '1000 W/m^2, in percent, 0 to 20, like 3 for a datasheet relative efficiency '
           'of 97%% at 200 W/m^2, for the PVWatts low-light adjustment, which has no effect '
           'from 1000 W/m^2 (default none: the same efficiency at any irradiance)')
    a('--loss-wiring-percent', type=float,
      help='DC wiring loss at the DC rating, in percent, 0 to 20; as resistive losses '
           'do, it falls in proportion to the power, so 2 is 1%% at half the DC rating '
           '(default none: any wiring loss is part of --loss-percent)')
    a('--ac-rating', type=float,
      help='inverter AC rating, in W, where the output clips (default --pdc0 times '
           '--inverter-efficiency, or times the efficiency at full load of '
           '--inverter-efficiency-curve)')
    a('--inverter-efficiency', type=float,
      help='inverter efficiency at its full rating, 0 exclusive to 1, like the CEC weighted '
           'efficiency, or the average of the maximum and European efficiencies; it falls '
           'at low power along the PVWatts curve, which takes the inverter size from '
           '--ac-rating, or --pdc0 without it (default %g)' % DEFAULT_INVERTER_EFFICIENCY)
    a('--inverter-efficiency-curve', type=efficiency_curve,
      help='inverter efficiency curve, in place of --inverter-efficiency: at least %d '
           'load=efficiency pairs from a datasheet, like '
           '10=96.2,20=97.6,30=97.9,50=98.1,75=98.0,100=97.8, each the efficiency at the '
           'nominal DC voltage, in percent, %g to 100 exclusive, at a load in percent of '
           "--ac-rating, 0 exclusive to 100; pvlib's Sandia inverter model is fitted to "
           'them (default none: the PVWatts curve)' % (MIN_CURVE_POINTS, MIN_CURVE_EFFICIENCY))
    return p


def parse(parser: argparse.ArgumentParser, argv=None) -> dict:
    """The keyword arguments for ghi_to_poa() or expected_power() from command
    arguments, using ghi_to_poa_parser() or expected_power_parser(): the options
    given. Raises InputError for an invalid option."""
    return {k: v for k, v in vars(parser.parse_args(argv)).items() if v is not None}
