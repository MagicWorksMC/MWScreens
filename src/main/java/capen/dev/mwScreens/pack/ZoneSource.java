package capen.dev.mwScreens.pack;

import org.bukkit.Location;

import java.util.Set;

/** Names (lowercase) of the regions at a location. Implemented with WorldGuard when it is installed. */
interface ZoneSource {
    Set<String> regionsAt(Location location);
}
