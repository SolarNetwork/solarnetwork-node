/* ==================================================================
 * InverterEfficiencyCurveTests.java - 14/12/2026 1:06:17 pm
 *
 * Copyright 2026 SolarNetwork.net Dev Team
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation; either version 2 of
 * the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA
 * 02111-1307 USA
 * ==================================================================
 */

package net.solarnetwork.node.datum.pvlib.test;

import static org.assertj.core.api.BDDAssertions.and;
import static org.assertj.core.groups.Tuple.tuple;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import org.junit.Test;
import net.solarnetwork.node.datum.pvlib.InverterEfficiencyCurve;
import net.solarnetwork.node.datum.pvlib.InverterEfficiencyCurve.Point;

/**
 * Test cases for the {@link InverterEfficiencyCurve} class.
 *
 * @author matt
 * @version 1.0
 */
@SuppressWarnings("static-access")
public class InverterEfficiencyCurveTests {

	private static final String CURVE = "10=96.2,20=97.6,30=97.9,50=98.1,75=98.0,100=97.8";

	private static Point point(String load, String efficiency) {
		return new Point(new BigDecimal(load), new BigDecimal(efficiency));
	}

	@Test
	public void parse() {
		// WHEN
		final InverterEfficiencyCurve curve = InverterEfficiencyCurve
				.parse(" 10=96.2, 20 = 97.6,30=97.9,50=98.1 ,75=98.0,100=97.8 ");

		// THEN
		// @formatter:off
		and.then(curve.points())
			.as("Points parsed from load=efficiency pairs")
			.extracting(Point::loadPercent, Point::efficiencyPercent)
			.containsExactly(
					tuple(new BigDecimal("10"), new BigDecimal("96.2")),
					tuple(new BigDecimal("20"), new BigDecimal("97.6")),
					tuple(new BigDecimal("30"), new BigDecimal("97.9")),
					tuple(new BigDecimal("50"), new BigDecimal("98.1")),
					tuple(new BigDecimal("75"), new BigDecimal("98.0")),
					tuple(new BigDecimal("100"), new BigDecimal("97.8")))
			;
		and.then(curve)
			.as("Text form is the pairs, without spaces")
			.hasToString(CURVE)
			;
		// @formatter:on
	}

	@Test
	public void parse_sortsByLoad() {
		// WHEN
		final InverterEfficiencyCurve curve = InverterEfficiencyCurve.parse("100=97.8,10=96.2,50=98.1");

		// THEN
		// @formatter:off
		and.then(curve)
			.as("Points in increasing load order")
			.hasToString("10=96.2,50=98.1,100=97.8")
			;
		// @formatter:on
	}

	@Test
	public void parse_emptyItems() {
		// WHEN
		final InverterEfficiencyCurve curve = InverterEfficiencyCurve
				.parse("10=96.2,,50=98.1,100=97.8,");

		// THEN
		// @formatter:off
		and.then(curve)
			.as("Empty items ignored, as in the map list form")
			.hasToString("10=96.2,50=98.1,100=97.8")
			;
		// @formatter:on
	}

	@Test
	public void parse_invalid() {
		// GIVEN
		final Map<String, String> cases = new LinkedHashMap<>();
		cases.put("10=96.2,50=98.1", "needs at least 3 load=efficiency points, not 2");
		cases.put("10=96.2, 20 97.6, 50=98.1, 100=97.8", "item [20 97.6] is not a load=efficiency pair");
		cases.put("10=96.2,20=high,50=98.1", "efficiency [high] is not a number");
		cases.put("10=96.2,x=97.6,50=98.1", "load [x] is not a number");
		cases.put("0=90,50=98.1,100=97.8", "point [0=90] load must be above 0 and at most 100");
		cases.put("10=96.2,50=98.1,110=97", "point [110=97] load must be above 0 and at most 100");
		// fractions, not percentages
		cases.put("0.1=0.962,0.5=0.981,1=0.978",
				"point [0.1=0.962] efficiency must be at least 50 and below 100");
		cases.put("10=96.2,50=100,100=97.8",
				"point [50=100] efficiency must be at least 50 and below 100");
		cases.put("10=96.2,10=97,50=98.1,100=97.8", "has a load given more than once");
		cases.put("10=96.2,10.0=97,50=98.1", "load [10.0] is given more than once");

		for ( Entry<String, String> c : cases.entrySet() ) {
			// WHEN
			// @formatter:off
			and.thenThrownBy(() -> InverterEfficiencyCurve.parse(c.getKey()))
				.as("Invalid curve [%s]", c.getKey())
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(c.getValue())
				;
			// @formatter:on
		}
	}

	@Test
	public void parse_none() {
		for ( String s : new String[] { null, "", "  " } ) {
			// WHEN
			// @formatter:off
			and.thenThrownBy(() -> InverterEfficiencyCurve.parse(s))
				.as("No curve in [%s]", s)
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("needs at least 3 load=efficiency points, not 0")
				;
			// @formatter:on
		}
	}

	@Test
	public void from_map() {
		// GIVEN
		// a JSON object in metadata, with number or text efficiencies
		final Map<String, Object> map = new LinkedHashMap<>(4);
		map.put("100", 97.8);
		map.put("10", "96.2");
		map.put("50", 98);

		// WHEN
		final InverterEfficiencyCurve curve = InverterEfficiencyCurve.from(map);

		// THEN
		// @formatter:off
		and.then(curve)
			.as("Curve from map of loads to efficiencies")
			.hasToString("10=96.2,50=98,100=97.8")
			;
		// @formatter:on
	}

	@Test
	public void from_values() {
		// GIVEN
		final InverterEfficiencyCurve curve = InverterEfficiencyCurve.parse(CURVE);
		final Map<String, Object> nullEfficiency = new LinkedHashMap<>(4);
		nullEfficiency.put("10", 96.2);
		nullEfficiency.put("50", null);
		nullEfficiency.put("100", 97.8);

		// THEN
		// @formatter:off
		and.then(InverterEfficiencyCurve.from(curve))
			.as("Curve is itself")
			.isSameAs(curve)
			;
		and.then(InverterEfficiencyCurve.from(CURVE))
			.as("Text parsed")
			.isEqualTo(curve)
			;
		and.thenThrownBy(() -> InverterEfficiencyCurve.from(null))
			.as("Null not a curve")
			.isInstanceOf(IllegalArgumentException.class)
			;
		and.thenThrownBy(() -> InverterEfficiencyCurve.from(nullEfficiency))
			.as("Null efficiency not a number")
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("efficiency [null] is not a number")
			;
		// @formatter:on
	}

	@Test
	public void points_copied() {
		// GIVEN
		final List<Point> points = new ArrayList<>(
				List.of(point("50", "98.1"), point("10", "96.2"), point("100", "97.8")));

		// WHEN
		final InverterEfficiencyCurve curve = new InverterEfficiencyCurve(points);
		points.clear();

		// THEN
		// @formatter:off
		and.then(curve.points())
			.as("Points copied, in load order")
			.containsExactly(point("10", "96.2"), point("50", "98.1"), point("100", "97.8"))
			;
		and.thenThrownBy(() -> curve.points().add(point("20", "97.6")))
			.as("Points cannot be changed")
			.isInstanceOf(UnsupportedOperationException.class)
			;
		// @formatter:on
	}

}
