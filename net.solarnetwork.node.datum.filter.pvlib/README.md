# pvlib GHI to POA Calculator Datum Filter

Inject a **plane-of-array** (POA) irradiance property based on a set of PV characteristics
and a measured **global horizontal irradiance** (GHI) property value, using the [pvlib][pvlib]
library.

The plugin also provides a **PV Expected Power Calculator (pvlib)** filter, which injects the
expected power of a PV array. See [README-ExpectedPower.md](./README-ExpectedPower.md) for more
information.

# Use

Once installed, a new **POA Irradiance Calculator (pvlib)** component will appear on the
**Settings > Datum Filter** page on your SolarNode. Click on the **Manage** button to configure
filters.

The general idea on how to use this filter can be used can be outlined like this:

1. You have a GHI irradiance measurement property collected by some source ID
2. You configure this filter to process that same source ID, telling it which property is the GHI
   measurement and configuring all the PV characteristics necessary for deriving a POA irradiance
   values from the GHI values.
3. Instead of configuring the PV characteristics on this filter itself, you can alternatively
   configure them in datum, node, or user metadata. See the
   [Metadata Parameters](#metadata-parameters) section for more details.

The filter calculates with the pvlib server that the `sn-pvlib` package, version 1.4 or later,
runs on the node. See the [Server URL](#server-url) section for more details.

<img alt="pvlib POA Irradiance Calculator filter settings" src="docs/solarnode-pvlib-poa-filter-settings@2x.png" width="950">

# Settings

Each filter configuration contains the following overall settings:

| Setting                 | Description                                                                                                                                                                                                                                                                                                         |
|:------------------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Service Name            | A unique ID for the filter, to be referenced by other components.                                                                                                                                                                                                                                                   |
| Service Group           | An optional service group name to assign.                                                                                                                                                                                                                                                                           |
| Source ID               | The source ID(s) to filter.                                                                                                                                                                                                                                                                                         |
| Required Mode           | If configured, an [operational mode][opmodes] that must be active for this filter to be applied.                                                                                                                                                                                                                    |
| Required Tag            | Only apply the filter on datum with the given tag. A tag may be prefixed with `!` to invert the logic so that the filter only applies to datum **without** the given tag. Multiple tags can be defined using a `,` delimiter, in which case **at least one** of the configured tags must match to apply the filter. |
| Metadata Service        | The **Service Name** of the Metadata Service to obtain the PV parameters from. See [Metadata Parameters](#metadata-parameters) for more information.                                                                                                                                                                |
| Metadata Path           | The [metadata path][meta-path] that will resolve the PV parameters from the configured **Metadata Service**. See [Metadata Parameters](#metadata-parameters) for more information.                                                                                                                                  |
| Alternate Metadata Path | An alternate [metadata path][meta-path] to resolve the PV parameters from the configured **Metadata Service**. See [Metadata Parameters](#metadata-parameters) for more information.                                                                                                                                |
| Use Node Location       | If enabled, then the location configured for this node in SolarNetwork will be used in preference to the **Latitude**, **Longitude**, and **Altitude** settings configured on this filter.                                                                                                                          |
| GHI Property            | The name of the datum property to obtain the GHI irradiance value from, to use in the **POA Property** calculation.                                                                                                                                                                                                 |
| POA Property            | The name of the datum property to populate with the calculated POA irradiance values.                                                                                                                                                                                                                               |
| Latitude                | The decimal latitude of the PV system.                                                                                                                                                                                                                                                                              |
| Longitude               | The decimal longitude of the PV system.                                                                                                                                                                                                                                                                             |
| Altitude                | The altitude of the PV system, in meters above sea level.                                                                                                                                                                                                                                                           |
| Time Zone               | The identifier of the time zone of the PV system, for example `Pacific/Auckland`. If not specified then the system default zone will be used.                                                                                                                                                                       |
| Azimuth                 | The angle of the PV array in degrees clockwise from true north that the PV system is facing.                                                                                                                                                                                                                        |
| Tilt                    | The angle of the PV array in degrees from horizontal, from `0` (facing directly upwards) to `90` (facing the horizon).                                                                                                                                                                                              |
| Minimum cos(zenith)     | The minimum value of `cos(zenith)` to allow when calculating the global clearness index.                                                                                                                                                                                                                            |
| Maximum Zenith          | The maximum zenith value to allow in DNI calculation.                                                                                                                                                                                                                                                               |
| Tracking                | If enabled, model a single-axis tracker: the **Tilt** and **Azimuth** settings are ignored and the panel orientation is calculated from the sun position and the tracker axis settings.                                                                                                                             |
| Axis Tilt               | The tilt of the tracker axis in degrees from horizontal. Defaults to `0`.                                                                                                                                                                                                                                           |
| Axis Azimuth            | The angle of the tracker axis in degrees clockwise from true north, for example `0` for a north-south axis. Defaults to `0`.                                                                                                                                                                                        |
| Maximum Angle           | The maximum tracker rotation angle in degrees from horizontal. Defaults to `90`.                                                                                                                                                                                                                                    |
| Backtrack               | If enabled, apply backtracking to avoid row-to-row shading, using the **Ground Coverage Ratio**.                                                                                                                                                                                                                    |
| Ground Coverage Ratio   | The ratio of PV row width to row spacing, used when **Backtrack** or **Bifacial** is enabled. Defaults to `0.2857`. Set a realistic value in bifacial mode, as the default overstates the rear-side gain.                                                                                                           |
| Bifacial                | If enabled, model bifacial modules in long rows on flat ground: the POA irradiance then includes the rear-side irradiance, weighted by the **Bifaciality** and loss factors.                                                                                                                                        |
| Bifaciality             | The ratio of rear to front module efficiency, from `0` to `1`, used when **Bifacial** is enabled. Defaults to `0.8`.                                                                                                                                                                                                |
| Albedo                  | The fraction of irradiance reflected by the ground, from `0` to `1`, for example `0.2` for grass or `0.8` for fresh snow. Defaults to `0.25`. Applies with or without **Bifacial**.                                                                                                                                 |
| Row Height              | The height of the PV row center above the ground, in the same units as **Row Pitch**, greater than `0` up to `100`, used when **Bifacial** is enabled. Defaults to `1.5`.                                                                                                                                           |
| Row Pitch               | The distance between adjacent PV rows, in the same units as **Row Height**, greater than `0` up to `1000`, used when **Bifacial** is enabled. Defaults to `5`.                                                                                                                                                      |
| Shade Factor            | The fractional rear-side irradiance loss from shading by the mounting structure, from `-1` to `0`, used when **Bifacial** is enabled. Defaults to `-0.02`.                                                                                                                                                          |
| Transmission Factor     | The fractional rear-side irradiance loss from module features such as the junction box, from `-1` to `0`, used when **Bifacial** is enabled. Defaults to `0`.                                                                                                                                                       |
| Transposition Model     | The transposition model name to use. See [pvlib][pvlib-transpose] for more info.                                                                                                                                                                                                                                    |
| Server URL              | The URL of the pvlib server to calculate with, by default `http://127.0.0.1:8099`, the server the `sn-pvlib` package runs on the node. Leave empty to run the **Command** instead. See [Server URL](#server-url) below.                                                                                             |
| Command                 | The external command to run when the **Server URL** is empty, where the parameters and GHI irradiance will be passed as arguments and the calculated POA irradiance is returned. See [Command](#command) below.                                                                                                     |
| Timeout                 | The maximum number of seconds to wait for the **Server URL** to connect and respond, or for the **Command** to finish, after which the request or command is stopped. Set to `0` to wait forever.                                                                                                                   |
| POA Result Key          | The result key to extract for the calculated POA irradiance value. When **Bifacial** is enabled, `poa_global` includes the weighted rear-side irradiance; use `poa_front` for the front-side value, for example to compare with a POA sensor.                                                                       |
| Expressions             | A list of expression configurations that are evaluated to derive datum property values from the calculation result. See [Expressions](#expressions) below.                                                                                                                                                          |

# Metadata Parameters

This filter can look up the PV characteristics from SolarNetwork [metadata][metadata]. If either
**Metadata Path** or **Alternate Metadata Path** are configured, then the filter will look for a
metadata object with properties as shown below, first from the datum metadata associated with the
source ID of the datum being filtered and then from any configured **Metadata Service**.

For example, a **Metadata Path** of `/pm/pv-characteristics` would work with metadata like
this:

```json
{
	"pm": {
		"pv-characteristics": {
			"lat": 41.18015,
			"lon": -73.8328,
			"alt": 10,
			"zone": "America/New_York",
			"pvArrayTilt": 7,
			"pvArrayAzimuth": 205,
			"minCosZenith": 3,
			"maxZenith": 83,
			"tracking": true,
			"pvAxisTilt": 0,
			"pvAxisAzimuth": 0,
			"maxAngle": 60,
			"backtrack": true,
			"gcr": 0.35,
			"bifacial": true,
			"bifaciality": 0.7,
			"albedo": 0.2,
			"pvRowHeight": 2,
			"pvRowPitch": 5.7,
			"shadeFactor": -0.02,
			"transmissionFactor": 0
		}
	}
}
```

The filter merges all possible PV characteristics from the settings on the filter itself and
metadata, in the following order, with **later sources overriding** earlier sources:

1. Filter settings
2. Metdata from the configured **Metadata Service**
3. Datum metadata associated with the source ID of the datum being filtered
4. **Latitude, longitude, and altitude** from the location configured for the node in SolarNetwork,
   if **Use Node Location** is enabled

The supported metadata parameters are:

| Metadata Key         | Description                                                                                                                                             |
|:---------------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------|
| `lat`                | Decimal latitude of the PV system                                                                                                                       |
| `lon`                | Decimal longitude of the PV system                                                                                                                      |
| `alt`                | Altitude of the PV system, in meters above sea level                                                                                                    |
| `zone`               | Time zone identifier of the PV system, for example `Pacific/Auckland`                                                                                   |
| `pvArrayTilt`        | PV array tilt angle value, in degrees from horizontal                                                                                                   |
| `pvArrayAzimuth`     | PV array angle value, in degrees clockwise from north                                                                                                   |
| `minCosZenith`       | Minimum value of `cos(zenith)` to allow when calculating global clearness index                                                                         |
| `maxZenith`          | Maximum zenith value to allow in DNI calculation                                                                                                        |
| `transpositionModel` | The transposition model name to use, one of `haydavies` or `perez-driesse`; defaults to `haydavies`                                                     |
| `tracking`           | `true` to model a single-axis tracker, in which case `pvArrayTilt` and `pvArrayAzimuth` are ignored; defaults to `false`                                |
| `pvAxisTilt`         | Tracker axis tilt angle value, in degrees from horizontal, between `0` and `90`; defaults to `0`                                                        |
| `pvAxisAzimuth`      | Tracker axis angle value, in degrees clockwise from north, between `0` and `360`; defaults to `0`                                                       |
| `maxAngle`           | Maximum tracker rotation angle value, in degrees from horizontal, greater than `0` up to `180`; defaults to `90`                                        |
| `backtrack`          | `true` to apply backtracking to avoid row-to-row shading, using `gcr`; defaults to `false`                                                              |
| `gcr`                | Ground coverage ratio (PV row width to row spacing), used for backtracking and bifacial mode, greater than `0` up to `1`; defaults to `0.2857`          |
| `bifacial`           | `true` to model bifacial modules, in which case the POA irradiance includes the rear side; defaults to `false`                                          |
| `bifaciality`        | Ratio of rear to front module efficiency, used in bifacial mode, between `0` and `1`; defaults to `0.8`                                                 |
| `albedo`             | Fraction of irradiance reflected by the ground, between `0` and `1`; defaults to `0.25`                                                                 |
| `pvRowHeight`        | Height of the PV row center above the ground, in the same units as `pvRowPitch`, used in bifacial mode, greater than `0` up to `100`; defaults to `1.5` |
| `pvRowPitch`         | Distance between adjacent PV rows, in the same units as `pvRowHeight`, used in bifacial mode, greater than `0` up to `1000`; defaults to `5`            |
| `shadeFactor`        | Fractional rear-side irradiance loss from shading by the mounting structure, used in bifacial mode, between `-1` and `0`; defaults to `-0.02`           |
| `transmissionFactor` | Fractional rear-side irradiance loss from module features such as the junction box, used in bifacial mode, between `-1` and `0`; defaults to `0`        |

# Expressions

This section covers the **POA Irradiance Calculator (pvlib)** filter. See the
[SolarNode Handbook](https://solarnetwork.github.io/solarnode-handbook/users/datum-filters/pvlib-expgen/#expressions)
for the expressions of the **PV Expected Power Calculator (pvlib)** filter.

Any number of [expressions][expr] can be configured on the **Expression** list. Expressions can
reference datum properties as usually, and additionally any properties returned by the
calculation, from the [pvlib server](#server-url) or the [command](#command). For example, the
server and the [def/ghi-to-poa.py](./def/ghi-to-poa.py) script return many properties, like these:

```json
{
	"date": "2024-11-18T10:24:47+13:00",
	"zone": "Pacific/Auckland",
	"ghi": 805.0,
	"dni": 844.5952562517782,
	"dhi": 151.71952235515488,
	"zenith": 39.3322587975266,
	"azimuth": 74.67509718383894,
	"min_cos_zenith": 0.065,
	"max_zenith": 87,
	"poa_global": 799.951169881113,
	"poa_direct": 648.6170024103126,
	"poa_diffuse": 151.3341674708004,
	"poa_sky_diffuse": 150.9512589662823,
	"poa_ground_diffuse": 0.38290850451810454
}
```

When **Tracking** is enabled the result also includes the calculated tracker orientation
properties `tracker_theta`, `aoi`, `surface_tilt`, and `surface_azimuth`.

Properties like `poa_global`, `poa_direct`, and so on can be used in expressions, for example you
could round the `poa_global` value to at most 3 digits with:

```
roundDown(poa_global, 3)
```

# Server URL

The filter calculates the POA irradiance with the pvlib server at the **Server URL**. By default
that is `http://127.0.0.1:8099`, the server the `sn-pvlib` package, version 1.4 or later, runs on
the node. The server keeps pvlib loaded between calculations, so a calculation takes far less time
than running the **Command**, which starts Python and loads pvlib every time. The filter posts the
[command options](#command) to the server's `/ghi-to-poa` path, as a JSON object of the option
names without their `--` (see [pvlib server](#pvlib-server) in the developer notes).

If the server cannot be reached, does not respond within the **Timeout**, or returns an error, the
filter logs the error and leaves the datum unchanged. It does not run the **Command** instead.

Leave the **Server URL** empty to run the **Command** for each datum instead.

# Command

The **Command** setting is the system-specific path to the command to run when the
**Server URL** is empty, where the parameters and GHI irradiance will be passed as arguments and
the calculated POA irradiance is returned. The command must accept the options shown below, and is
expected to output a JSON object. The [def/ghi-to-poa.py](./def/ghi-to-poa.py) script is an
example of such a command.

| Command Option          | Description                                                                                                                                                                                   |
|:------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `--latitude`            | The decimal latitude                                                                                                                                                                          |
| `--longitude`           | The decimal longitude                                                                                                                                                                         |
| `--altitude`            | The altitude in meters above sea level                                                                                                                                                        |
| `--zone`                | Time zone identifier, for example `Pacific/Auckland`                                                                                                                                          |
| `--array-tilt`          | PV tilt angle value, in degrees from horizontal                                                                                                                                               |
| `--array-azimuth`       | PV array angle value, in degrees clockwise from north                                                                                                                                         |
| `--min-cos-zenith`      | Minimum value of `cos(zenith)` to allow when calculating global clearness index                                                                                                               |
| `--max-zenith`          | Maximum zenith value to allow in DNI calculation                                                                                                                                              |
| `--date`                | Local timestamp in the **Time Zone**, with its UTC offset, in ISO 8601 format, for example `2026-04-05T02:30+12:00`                                                                           |
| `--irradiance`          | The GHI irradiance to calculate the POA irradiance value for                                                                                                                                  |
| `--transpose`           | The optional transposition model name to use, for example `haydavies`                                                                                                                         |
| `--tracking`            | `true` to model a single-axis tracker, in which case `--array-tilt` and `--array-azimuth` are ignored; defaults to `false`                                                                    |
| `--axis-tilt`           | Tracker axis tilt angle value, in degrees from horizontal, between `0` and `90`; defaults to `0`; must be `0` in bifacial mode                                                                |
| `--axis-azimuth`        | Tracker axis angle value, in degrees clockwise from north, between `0` and `360`; defaults to `0`                                                                                             |
| `--max-angle`           | Maximum tracker rotation angle value, in degrees from horizontal, greater than `0` up to `180`; defaults to `90`                                                                              |
| `--backtrack`           | `true` to apply backtracking to avoid row-to-row shading, using `--gcr`; defaults to `false`                                                                                                  |
| `--gcr`                 | Ground coverage ratio (PV row width to row spacing), used for backtracking and bifacial mode, greater than `0` up to `1`; defaults to `0.2857`                                                |
| `--bifacial`            | `true` to model bifacial modules, in which case `poa_global` includes the rear side; transposition models other than `haydavies` or `isotropic` fall back to `haydavies`; defaults to `false` |
| `--bifaciality`         | Ratio of rear to front module efficiency, used in bifacial mode, between `0` and `1`; defaults to `0.8`                                                                                       |
| `--albedo`              | Fraction of irradiance reflected by the ground, between `0` and `1`; defaults to `0.25`                                                                                                       |
| `--height`              | Height of the PV row center above the ground, in the same units as `--pitch`, used in bifacial mode, greater than `0` up to `100`; defaults to `1.5`                                          |
| `--pitch`               | Distance between adjacent PV rows, in the same units as `--height`, used in bifacial mode, greater than `0` up to `1000`; defaults to `5`                                                     |
| `--shade-factor`        | Fractional rear-side irradiance loss from shading by the mounting structure, used in bifacial mode, between `-1` and `0`; defaults to `-0.02`                                                 |
| `--transmission-factor` | Fractional rear-side irradiance loss from module features such as the junction box, used in bifacial mode, between `-1` and `0`; defaults to `0`                                              |

# Developer Setup

To work with the [def/ghi-to-poa.py](./def/ghi-to-poa.py) and
[def/pv-expected-power.py](./def/pv-expected-power.py) scripts, and the
[pvlib server](#pvlib-server), setup a Python virtual environment one time, for example:

```sh
# create virtual environment
python3 -m venv ~/.python/venv/solarnode

# activate virtual environment
source ~/.python/venv/solarnode/bin/activate

# install deps
pip install pvlib
```

Each time you want to work with the environment in a new shell, execute

```sh
source ~/.python/venv/solarnode/bin/activate
```

You can execute the [ghi-to-poa.py](./def/ghi-to-poa.py) script like:

```sh
python def/ghi-to-poa.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --array-tilt 2.5 --array-azimuth 170 \
  --date 2024-11-16T10:00 --irradiance 1000
```

Or with single-axis tracking enabled:

```sh
python def/ghi-to-poa.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --tracking true --axis-azimuth 0 \
  --backtrack true --gcr 0.35 \
  --date 2024-11-16T10:00 --irradiance 1000
```

Or with bifacial modules on single-axis tracking:

```sh
python def/ghi-to-poa.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --tracking true --axis-azimuth 0 \
  --backtrack true --gcr 0.35 \
  --bifacial true --bifaciality 0.7 --albedo 0.2 --height 2 --pitch 5.7 \
  --date 2024-11-16T10:00 --irradiance 1000
```

## Expected power script

The [def/pv-expected-power.py](./def/pv-expected-power.py) script calculates the expected power of
one PV array from an irradiance reading. It accepts the same options as
[ghi-to-poa.py](./def/ghi-to-poa.py), and more for the array's DC rating, temperature, age, losses
and inverter. Run it with `--help` to see them all. Its calculation is in
[def/sn_pvlib.py](./def/sn_pvlib.py), which the [pvlib server](#pvlib-server) also uses.

You can execute it with a GHI irradiance reading like:

```sh
python def/pv-expected-power.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --array-tilt 15 --array-azimuth 90 \
  --pdc0 6000 --gamma-pdc -0.0035 --ac-rating 5000 --install-date 2021-03-01 \
  --date 2026-11-19T09:00 --irradiance 600 --temp-air 17
```

Or with a POA irradiance reading from a sensor in the array plane, and a module temperature reading:

```sh
python def/pv-expected-power.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --array-tilt 15 --array-azimuth 90 --pdc0 6000 \
  --date 2026-11-19T09:00 --poa 800 --temp-module 45
```

Or with a POA irradiance reading from a sensor on an east-facing roof, for a west-facing array:

```sh
python def/pv-expected-power.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --array-tilt 15 --array-azimuth 270 --pdc0 6000 \
  --date 2026-11-19T09:00 --poa 800 --poa-sensor-azimuth 90
```

Or for a bifacial array with front and rear POA readings, a low-light loss, and a wiring loss that
falls with the power, taken out of the other losses:

```sh
python def/pv-expected-power.py --latitude -36.8509 --longitude 174.7645 \
  --zone Pacific/Auckland --array-tilt 15 --array-azimuth 90 --pdc0 6000 \
  --bifacial true --gcr 0.4 --date 2026-11-19T09:00 --poa 800 --poa-back 95 \
  --loss-percent 9.61 --loss-low-light-percent 3 --loss-wiring-percent 2
```

The script outputs a JSON object. The expected AC power is `p_ac`, in watts. For example, the first
command above outputs:

```json
{
	"date": "2026-11-19T09:00",
	"zone": "Pacific/Auckland",
	"irradiance_source": "ghi",
	"ghi": 600.0,
	"dni": 889.6671607054991,
	"dhi": 102.74230868109538,
	"zenith": 56.01847633648743,
	"azimuth": 89.71062300559339,
	"min_cos_zenith": 0.065,
	"max_zenith": 87.0,
	"poa_global": 798.7724065674765,
	"poa_direct": 671.2496401256591,
	"poa_diffuse": 127.52276644181742,
	"poa_sky_diffuse": 124.96720341349754,
	"poa_ground_diffuse": 2.5555630283198765,
	"aoi": 41.0187153014971,
	"surface_tilt": 15.0,
	"surface_azimuth": 90.0,
	"effective_irradiance": 793.5178842981701,
	"temp_air": 17.0,
	"wind_speed": 1.0,
	"temp_cell": 40.471075985063614,
	"pdc0": 6000.0,
	"age": 5.71937029431896,
	"degradation_factor": 0.9717384619416162,
	"loss_percent": 11.418206895118011,
	"p_dc": 3876.3650066536984,
	"pac0": 5000.0,
	"p_ac": 3729.4799096409847,
	"clipping": false
}
```

The [def/pv-expected-power-check.py](./def/pv-expected-power-check.py) script checks the expected
power script. Run it in the virtual environment:

```sh
python def/pv-expected-power-check.py
```

It checks that:

- the expected power matches that of pvlib's own `ModelChain` for fixed and tracking arrays through
  a day, and with a low-light loss
- the POA irradiance values match those of [ghi-to-poa.py](./def/ghi-to-poa.py) for the same
  options
- the irradiance readings and the other options work as described in `--help`, and that errors are
  reported on one line of standard error, as SolarNode expects

## pvlib server

The [def/sn-pvlib-server.py](./def/sn-pvlib-server.py) script is a local HTTP server for the
calculations of both scripts, which the filter calls at its **Server URL**. Starting Python and
importing pvlib takes most of a script's time, and the server does that only once. Start it in the
virtual environment:

```sh
python def/sn-pvlib-server.py
```

It listens on `127.0.0.1` port `8099`, so only programs on the same computer can call it. To let
other computers call it too, give `--host` another IP address, such as `0.0.0.0` for every IPv4
address. The server has no authentication, so it logs a warning when it listens on any address
but a loopback one. Give `--port` to use another port. Started by systemd socket activation, it
uses the socket systemd passes instead. It exits after 30 minutes without a connection, or the
number of seconds given with `--idle-timeout` (`0` to never exit). It serves:

| Request                   | Body                                                           | Response                                                                       |
|:--------------------------|:---------------------------------------------------------------|:-------------------------------------------------------------------------------|
| `POST /ghi-to-poa`        | A JSON object of the `ghi-to-poa.py` options, without the `--` | The JSON object `ghi-to-poa.py` outputs                                        |
| `POST /pv-expected-power` | A JSON object of the `pv-expected-power.py` options, likewise  | The JSON object `pv-expected-power.py` outputs                                 |
| `GET /health`             | None                                                           | The server's Python and library versions, uptime, and request and error counts |

For example, the first `ghi-to-poa.py` command above as a request:

```sh
curl -s http://127.0.0.1:8099/ghi-to-poa -d '{
  "latitude": -36.8509, "longitude": 174.7645, "zone": "Pacific/Auckland",
  "array-tilt": 2.5, "array-azimuth": 170, "date": "2024-11-16T10:00", "irradiance": 1000
}'
```

Option values can be JSON numbers, booleans or strings, and `null` is the same as leaving the option
out. An invalid request returns status 400 with a JSON object whose `error` is the message the script
would print, for example:

```json
{"error": "--latitude: value '95.0' not a number between -90 and 90"}
```

`/ghi-to-poa` returns the same values as `ghi-to-poa.py` for every plausible reading, because the
server calculates the POA irradiance with the expected power script's code in
[def/sn_pvlib.py](./def/sn_pvlib.py). That code differs on purpose for these inputs:

- a local time repeated when daylight saving time ends is taken as the standard time, and a local
  time it skips is moved forward, where `ghi-to-poa.py` fails
- a GHI below 0 is taken as 0, where `ghi-to-poa.py` gives a negative POA
- DNI is capped at the extraterrestrial irradiance, so a GHI that is impossible for the sun position
  does not give an impossible POA
- a negative tilt is the same tilt facing the other way, where `ghi-to-poa.py`'s Perez model gives
  another POA
- it rejects some options `ghi-to-poa.py` accepts: a missing latitude, longitude or GHI, which
  `ghi-to-poa.py` takes as 0; a GHI above 2000 W/m²; a latitude, longitude or tilt out of range; a
  number that is not finite; and an unknown transposition model in bifacial mode

The [def/sn-pvlib-server-check.py](./def/sn-pvlib-server-check.py) script checks the server. Run it
in the virtual environment:

```sh
python def/sn-pvlib-server-check.py
```

It checks that:

- each endpoint returns its script's output for the same options, except for the inputs above,
  which differ as described
- errors are returned as JSON, with the script's message for invalid options
- the server answers requests on a kept-alive connection without delay, serves clients
  concurrently, exits when idle, listens on the `--host` address, IPv6 included, warns when that
  is not a loopback address, and works with systemd socket activation, when
  `systemd-socket-activate` is installed

[expr]: https://solarnetwork.github.io/solarnode-handbook/users/expressions/
[metadata]: https://github.com/SolarNetwork/solarnetwork/wiki/SolarNet-API-global-objects#metadata
[meta-path]: https://github.com/SolarNetwork/solarnetwork/wiki/SolarNet-API-global-objects#metadata-filter-key-paths
[opmodes]: https://github.com/SolarNetwork/solarnetwork/wiki/SolarNode-Operational-Modes
[pvlib]: https://pvlib-python.readthedocs.io/
[pvlib-sheds]: https://pvlib-python.readthedocs.io/en/stable/reference/generated/pvlib.bifacial.infinite_sheds.get_irradiance.html
[pvlib-transpose]: https://pvlib-python.readthedocs.io/en/v0.10.4/reference/irradiance/transposition.html

