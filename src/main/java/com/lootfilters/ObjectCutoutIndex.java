package com.lootfilters;

import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The allowlisted scene objects currently loaded, so the overlay can cut them out of the item overlay without
 * walking the scene every frame.
 * <p>
 * This is fed by spawn/despawn events rather than scanned. After every map load the client replays a spawn event for
 * every object in the new scene, so an event-driven index is complete by construction. A scan is only needed on
 * startup, where those events fired before we subscribed, and when the allowlist GAINS a name, which can uncover
 * objects already standing in the scene.
 * <p>
 * Unlike {@link TileItemIndex} this is a flat list, not keyed by tile- nothing ever looks an occluding object up by
 * tile, and the expected population is a handful of entries.
 * <p>
 * Everything here must run on the client thread; resolving an object name goes through the client's definition cache.
 */
@Singleton
public class ObjectCutoutIndex {
    @Inject private Client client;

    private final List<GameObject> objects = new ArrayList<>();
    private Set<String> allowedNames = Set.of();
    /**
     * Whether each object id resolves to an allowlisted name. put() runs tens of thousands of times per map load and
     * a composition lookup on each would be a visible hitch, so every distinct id is classified once and remembered.
     * Cleared whenever the allowlist changes.
     */
    private final Map<Integer, Boolean> idAllowed = new HashMap<>();

    public List<GameObject> getObjects() {
        return objects;
    }

    public boolean isEmpty() {
        return objects.isEmpty();
    }

    public boolean isAllowed(int id) {
        if (allowedNames.isEmpty()) {
            return false;
        }
        var cached = idAllowed.get(id);
        if (cached != null) {
            return cached;
        }
        var allowed = allowedNames.contains(nameOf(id));
        idAllowed.put(id, allowed);
        return allowed;
    }

    /**
     * @return the object's name lowercased, or "" when it has none. Multilocs are resolved through their impostor so
     * that the name matches what the player sees in the menu.
     */
    private String nameOf(int id) {
        var composition = client.getObjectDefinition(id);
        if (composition == null) {
            return "";
        }
        if (composition.getImpostorIds() != null) {
            var impostor = composition.getImpostor(); // throws if impostorIds is null, hence the guard above
            if (impostor != null) {
                composition = impostor;
            }
        }
        var name = composition.getName();
        return name == null || name.equals("null") ? "" : name.toLowerCase();
    }

    public void put(GameObject object) {
        if (object == null || !isAllowed(object.getId())) {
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
        idAllowed.clear();
        // the plugin object survives a disable/enable cycle, so the allowlist has to go too. otherwise setAllowed
        // sees an unchanged list on the next startUp, reports nothing added, and skips the rescan that would have
        // rebuilt this from the live scene.
        allowedNames = Set.of();
    }

    /**
     * @return whether a rescan is needed. Only a name the allowlist did not already have can uncover objects already
     * standing in the scene; a removal is serviced here for free.
     */
    public boolean setAllowed(Set<String> names) {
        var added = !allowedNames.containsAll(names);

        allowedNames = names;
        idAllowed.clear(); // a name change can flip any id's verdict in either direction
        objects.removeIf(it -> !isAllowed(it.getId()));
        return added;
    }

    /**
     * Walks a whole world view and indexes everything allowlisted. Costs roughly a millisecond, which is fine as a
     * one-off on startup or a right-click, and is the same walk the client itself does on every loading screen.
     */
    public void rescan(WorldView worldView) {
        if (allowedNames.isEmpty() || worldView == null) {
            return;
        }
        var scene = worldView.getScene();
        if (scene == null) {
            return;
        }

        for (Tile[][] plane : scene.getTiles()) {
            for (Tile[] column : plane) {
                for (var tile : column) {
                    if (tile == null) {
                        continue;
                    }
                    var gameObjects = tile.getGameObjects(); // allocates- fine for a one-off, not per frame
                    if (gameObjects == null) {
                        continue;
                    }
                    for (var object : gameObjects) {
                        put(object);
                    }
                }
            }
        }
    }
}
