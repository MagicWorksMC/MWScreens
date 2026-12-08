package capen.dev.mwScreens.pack;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import org.bukkit.Location;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * WorldGuard lookup. Only loaded when WorldGuard is enabled, so MWscreens still starts without it.
 * Uses WorldGuard's query cache, which is what WorldGuard itself uses on every player move.
 */
final class WorldGuardZones implements ZoneSource {

    private final RegionQuery query = WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery();

    @Override
    public Set<String> regionsAt(Location location) {
        ApplicableRegionSet set = query.getApplicableRegions(BukkitAdapter.adapt(location));
        Set<String> out = new HashSet<>();
        for (ProtectedRegion r : set) {
            out.add(r.getId().toLowerCase(Locale.ROOT));
        }
        return out;
    }
}
