package com.lootfilters;

import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.lootfilters.util.TextUtil.parseCsv;

/**
 * The allowlisted scene objects currently loaded, so the overlay can cut them out of the item overlay without
 * walking the scene every frame.
 * <p>
 * This is fed by spawn/despawn events rather than scanned. After every map load the client replays a spawn event for
 * every object in the new scene, so an event-driven index is complete by construction. A full walk is only needed
 * when the allowlist itself changes, which is what {@link #reset} does.
 * <p>
 * Unlike {@link TileItemIndex} this is a flat list, not keyed by tile- nothing ever looks an occluding object up by
 * tile, and the expected population is a handful of entries.
 * <p>
 * Everything here runs on the client thread; resolving an object name goes through the client's definition cache.
 */
@Singleton
public class ObjectCutoutIndex {
    // reached from put() on the spawn-event path, which has no plugin handle, hence the injection
    @Inject private Client client;

    private final List<GameObject> objects = new ArrayList<>();
    private Set<String> allowedNames = Set.of();

    public List<GameObject> getObjects() {
        return objects;
    }

    public int size() {
        return objects.size();
    }

    public boolean isEmpty() {
        return objects.isEmpty();
    }

    public boolean isAllowed(String name) {
        return name != null && allowedNames.contains(name.toLowerCase());
    }

    /**
     * What an object is called, lowercased, or "" when it has no usable name. This is the single definition: the menu
     * writes this string into the allowlist and the index matches against it, so the two sides cannot disagree.
     */
    public String nameOf(int id) {
        var composition = impostorOf(client.getObjectDefinition(id));
        if (composition == null) {
            return "";
        }
        var name = composition.getName();
        return name == null || name.isBlank() || name.equals("null") ? "" : name.toLowerCase();
    }

    /**
     * Resolves a multiloc to whatever the player's state says it currently transmogrifies into. getImpostor() throws
     * when there are no impostor ids, hence the guard.
     */
    public static ObjectComposition impostorOf(ObjectComposition composition) {
        if (composition == null || composition.getImpostorIds() == null) {
            return composition;
        }
        var impostor = composition.getImpostor();
        return impostor != null ? impostor : composition;
    }

    public void put(GameObject object) {
        // the empty-allowlist check comes first so that users who never touch the feature pay one field read per
        // spawn, and never a composition lookup
        if (object == null || allowedNames.isEmpty() || !isAllowed(nameOf(object.getId()))) {
            return;
        }
        // the client stores one GameObject into every tile it covers, so a scan offers a 3x3 cannon nine times.
        // identity is the right test- the spawn path never duplicates, so this only ever fires during a rescan.
        for (var it : objects) {
            if (it == object) {
                return;
            }
        }
        objects.add(object);
    }

    public void remove(GameObject object) {
        objects.removeIf(it -> it == object);
    }

    public void remove(WorldView worldView) {
        objects.removeIf(it -> {
            var wv = it.getWorldView(); // resolved by id, so it goes null once the view is gone
            return wv == null || wv.getId() == worldView.getId();
        });
    }

    public void clear() {
        objects.clear();
        allowedNames = Set.of();
    }

    /**
     * Rebuilds from the configured allowlist. The scene walk costs roughly a millisecond, which is fine for the two
     * things that trigger it- plugin start, and the user editing the list- and is the same walk the client itself
     * performs on every loading screen.
     */
    public void reset(LootFiltersPlugin plugin) {
        clear();
        allowedNames = parseCsv(plugin.getConfig().overlaysBelowObjectNames())
                .map(String::toLowerCase)
                .collect(Collectors.toSet());
        if (allowedNames.isEmpty()) {
            return;
        }

        var topLevel = plugin.getClient().getTopLevelWorldView();
        if (topLevel == null) {
            return;
        }
        rescan(topLevel);
        for (var entity : topLevel.worldEntities()) {
            rescan(entity.getWorldView());
        }
    }

    private void rescan(WorldView worldView) {
        if (worldView == null || worldView.getScene() == null) {
            return;
        }
        for (Tile[][] plane : worldView.getScene().getTiles()) {
            for (Tile[] column : plane) {
                for (var tile : column) {
                    if (tile == null || tile.getGameObjects() == null) {
                        continue;
                    }
                    for (var object : tile.getGameObjects()) {
                        put(object);
                    }
                }
            }
        }
    }
}
