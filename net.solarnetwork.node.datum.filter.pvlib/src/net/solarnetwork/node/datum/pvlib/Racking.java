/* ==================================================================
 * Racking.java - 1/12/2026 1:35:45 pm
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

package net.solarnetwork.node.datum.pvlib;

import org.jspecify.annotations.Nullable;

/**
 * Enumeration of supported PV module racking types, which choose the parameters
 * of the SAPM cell temperature model.
 *
 * @author matt
 * @version 1.0
 * @since 2.5
 */
public enum Racking {

	/** Glass-polymer modules on an open rack. */
	OpenRackGlassPolymer("open_rack_glass_polymer"),

	/** Glass-glass modules on an open rack. */
	OpenRackGlassGlass("open_rack_glass_glass"),

	/** Glass-glass modules mounted close to a roof. */
	CloseMountGlassGlass("close_mount_glass_glass"),

	/** Glass-polymer modules with an insulated back. */
	InsulatedBackGlassPolymer("insulated_back_glass_polymer"),

	;

	private final String key;

	private Racking(String key) {
		this.key = key;
	}

	/**
	 * Get the key value.
	 *
	 * @return the key
	 */
	public final String getKey() {
		return key;
	}

	/**
	 * Get an enum instance for a key value.
	 *
	 * @param key
	 *        the key, or the enum name
	 * @return the enum
	 * @throws IllegalArgumentException
	 *         if {@code key} is not a valid value
	 */
	public static Racking forKey(@Nullable String key) {
		for ( Racking e : Racking.values() ) {
			if ( e.name().equals(key) || e.key.equalsIgnoreCase(key) ) {
				return e;
			}
		}
		throw new IllegalArgumentException("Unknown Racking key [" + key + "]");
	}

}
