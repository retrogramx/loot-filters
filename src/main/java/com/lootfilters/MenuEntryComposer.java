package com.lootfilters;

import com.lootfilters.model.PluginTileItem;
import lombok.AllArgsConstructor;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.GameObject;
import net.runelite.api.KeyCode;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.coords.WorldPoint;

import java.awt.Color;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.lootfilters.util.CollectionUtil.findBounds;
import static com.lootfilters.util.TextUtil.abbreviate;
import static net.runelite.client.util.ColorUtil.colorTag;
import static net.runelite.client.util.ColorUtil.wrapWithColorTag;

@AllArgsConstructor
public class MenuEntryComposer {
    private final LootFiltersPlugin plugin;

    public void onMenuEntryAdded(MenuEntry entry) { // recolor/add quantity
        if (!isGroundItem(entry)) {
            return;
        }

        var items = getItemsForEntry(entry);
        if (isIndeterminate(items)) {
            var quantity = items.stream().mapToInt(PluginTileItem::getQuantity).sum();
            var deprioritized = plugin.getConfig().deprioritizeHidden() && items.stream().allMatch(this::isHidden);
            entry.setTarget(entry.getTarget() + " (" + quantity + ")");
            entry.setDeprioritized(deprioritized);
            return;
        }

        var item = items.get(0);
        var match = plugin.getDisplayIndex().get(item);

        entry.setDeprioritized(plugin.getConfig().deprioritizeHidden() && match.isHidden());
        var color = match.isHidden() && plugin.getConfig().recolorHidden()
                ? plugin.getConfig().hiddenColor()
                : match.getMenuTextColor();
        entry.setTarget(buildTargetText(item, entry.getTarget(), color));
    }

    /**
     * Adds the object cutout toggle. Gated on shift because an always-present entry would put an extra row on every
     * object menu in the game; shift is also what core's own object plugins use, so it is what players expect.
     * <p>
     * onClientTick early-returns while a menu is open, so nothing here gets clobbered by the sort/collapse pass.
     */
    public void onMenuOpened(MenuEntry[] entries) {
        if (!plugin.getClient().isKeyPressed(KeyCode.KC_SHIFT)) {
            return;
        }

        // anchor on Examine specifically. It sits near the bottom of the menu, which is where an out-of-band plugin
        // action belongs- inserting next to the object's own ops puts a toggle between Fire and Pick-up, where a
        // misclick costs you a cannonball or your cannon.
        for (var i = 0; i < entries.length; ++i) {
            if (entries[i].getType() != MenuAction.EXAMINE_OBJECT) {
                continue;
            }
            var object = findGameObject(entries[i]);
            if (object == null) {
                continue;
            }

            var name = objectName(object.getId());
            if (name.isEmpty()) {
                continue; // nothing sensible to put in the allowlist
            }
            var below = plugin.isObjectCutoutEnabled(name);
            Consumer<MenuEntry> onClick = e -> {
                plugin.toggleObjectCutout(name);
                plugin.addChatMessage("Item overlay will draw " + (below ? "above " : "below ") + name + ".");
            };

            plugin.getClient().getMenu().createMenuEntry(i)
                    .setOption("[Loot Filters]: " + (below ? "Draw-Above" : "Draw-Below"))
                    .setTarget(entries[i].getTarget())
                    .setType(MenuAction.RUNELITE)
                    .setWorldViewId(entries[i].getWorldViewId())
                    .onClick(onClick);
            return; // one toggle per menu, however many ops the object has
        }
    }

    /**
     * Resolves a menu entry back to the object it refers to. Ported from core's InteractHighlightPlugin, which is the
     * world-view-aware version of the same lookup.
     */
    private GameObject findGameObject(MenuEntry entry) {
        if (!isSceneObject(entry.getType())) {
            return null;
        }
        var wv = plugin.getClient().getWorldView(entry.getWorldViewId());
        if (wv == null || wv.getScene() == null) {
            return null;
        }

        // scene params are relative to the ordinary scene, the tile array is the extended one
        var offset = wv.isTopLevel() ? (Constants.EXTENDED_SCENE_SIZE - Constants.SCENE_SIZE) / 2 : 0;
        var x = entry.getParam0() + offset;
        var y = entry.getParam1() + offset;
        var plane = wv.getPlane();
        var tiles = wv.getScene().getExtendedTiles();
        if (plane < 0 || plane >= tiles.length
                || x < 0 || x >= tiles[plane].length
                || y < 0 || y >= tiles[plane][x].length) {
            return null; // a stale entry after a region load would otherwise throw out of a menu callback
        }

        var tile = tiles[plane][x][y];
        if (tile == null || tile.getGameObjects() == null) {
            return null;
        }
        for (var object : tile.getGameObjects()) {
            if (object != null && objectIdEquals(object.getId(), entry.getIdentifier())) {
                return object;
            }
        }
        return null;
    }

    /**
     * EXAMINE_OBJECT carries the transformed id while TileObject#getId returns the base one, so a multiloc has to be
     * resolved through its impostor before the two can be compared.
     */
    private boolean objectIdEquals(int baseId, int menuId) {
        if (baseId == menuId) {
            return true;
        }
        var composition = plugin.getClient().getObjectDefinition(baseId);
        if (composition == null || composition.getImpostorIds() == null) {
            return false; // getImpostor() throws when there are no impostor ids
        }
        var impostor = composition.getImpostor();
        return impostor != null && impostor.getId() == menuId;
    }

    private String objectName(int id) {
        var composition = plugin.getClient().getObjectDefinition(id);
        if (composition == null) {
            return "object";
        }
        if (composition.getImpostorIds() != null) {
            var impostor = composition.getImpostor();
            if (impostor != null) {
                composition = impostor;
            }
        }
        var name = composition.getName();
        return name == null || name.isBlank() || name.equals("null") ? "" : name;
    }

    private static boolean isSceneObject(MenuAction type) {
        switch (type) {
            case GAME_OBJECT_FIRST_OPTION:
            case GAME_OBJECT_SECOND_OPTION:
            case GAME_OBJECT_THIRD_OPTION:
            case GAME_OBJECT_FOURTH_OPTION:
            case GAME_OBJECT_FIFTH_OPTION:
            case EXAMINE_OBJECT:
                return true;
            default:
                return false;
        }
    }

    public void onClientTick() { // sort -> collapse
        if (plugin.getClient().isMenuOpen()) {
            return;
        }

        var entries = sortEntries(plugin.getClient().getMenu().getMenuEntries());
        if (plugin.getConfig().collapseEntries()) {
            entries = collapseEntries(entries);
        }
        if (plugin.getConfig().showAnalyzer()) {
            entries = addAnalyzers(entries);
        }
        plugin.getClient().getMenu().setMenuEntries(entries);
    }

    private MenuEntry[] sortEntries(MenuEntry[] entries) {
        var bounds = findBounds(List.of(entries), MenuEntryComposer::isGroundItem);
        if (bounds[0] == -1) { // no items to sort
            return entries;
        }

        var items = Arrays.copyOfRange(entries, bounds[0], bounds[1]);
        var sortedItems = Arrays.stream(items).sorted((i, j) -> {
            var itemsI = getItemsForEntry(i);
            var itemsJ = getItemsForEntry(j);
            var displayI = isIndeterminate(itemsI) ? null : plugin.getDisplayIndex().get(itemsI.get(0));
            var displayJ = isIndeterminate(itemsJ) ? null : plugin.getDisplayIndex().get(itemsJ.get(0));
            var sortI = displayI != null ? displayI.getMenuSort() : 0;
            var sortJ = displayJ != null ? displayJ.getMenuSort() : 0;
            return sortI - sortJ;
        }).toArray(MenuEntry[]::new);

        var sorted = entries.clone();
        for (var i = bounds[0]; i < bounds[1]; ++i) {
            sorted[i] = sortedItems[i - bounds[0]];
        }
        return sorted;
    }

    private MenuEntry[] collapseEntries(MenuEntry[] entries) {
        var itemCounts = Stream.of(entries)
                .filter(MenuEntryComposer::isGroundItem)
                .collect(Collectors.groupingBy(MenuEntryComposer::entrySlug, Collectors.counting()));

        // the displayed list is built IN REVERSE of the actual array contents - so you have to collapse in reverse as
        // well, otherwise you will break the original order
        // this is accomplished trivially by reverse -> collapse -> reverse
        var reversed = Arrays.asList(entries);
        Collections.reverse(reversed);

        var collapsed = reversed.stream()
                .map(it -> isGroundItem(it)
                        ? withCount(it, itemCounts.getOrDefault(entrySlug(it), 1L))
                        : it)
                .distinct()
                .collect(Collectors.toList());
        Collections.reverse(collapsed);

        return collapsed.toArray(MenuEntry[]::new);
    }

    private MenuEntry[] addAnalyzers(MenuEntry[] entries) {
        return Arrays.stream(entries)
                .flatMap(it -> isGroundItem(it, false)
                        ? Stream.of(it, getAnalyzer(it))
                        : Stream.of(it))
                .toArray(MenuEntry[]::new);
    }

    private MenuEntry getAnalyzer(MenuEntry entry) {
        var item = getItemsForEntry(entry).get(0);
        var display = plugin.getDisplayIndex().get(item);
        Consumer<MenuEntry> onClick = (e) -> {
            var trace = display.getEvalTrace();
            if (trace.isEmpty()) {
                plugin.addChatMessage(item.getName() + " did not match any config list or filter rule.");
            } else if (trace.size() == 1 && trace.get(0) == -4) {
                plugin.addChatMessage(item.getName() + " is hidden by the 'Item lists' -> 'Hidden items' setting.");
            } else if (trace.size() == 1 && trace.get(0) == -3) {
                plugin.addChatMessage(item.getName() + " is highlighted by the 'Item lists' -> 'Highlighted items' setting.");
            } else if (trace.size() == 1 && trace.get(0) == -2) {
                plugin.addChatMessage(item.getName() + " is hidden by the 'General' -> 'Item spawn filter' setting.");
            } else if (trace.size() == 1 && trace.get(0) == -1) {
                plugin.addChatMessage(item.getName() + " is hidden by the 'General' -> 'Ownership filter' setting.");
            } else {
                plugin.addChatMessage(item.getName() + " matched lines " + trace);
            }
        };

        return plugin.getClient().getMenu().createMenuEntry(-1)
                .setOption("[Loot Filters]: Analyze")
                .setTarget(entry.getTarget())
                .setType(MenuAction.RUNELITE)
                .onClick(onClick);
    }

    private MenuEntry withCount(MenuEntry entry, long count) {
        return count > 1
                ? entry.setTarget(entry.getTarget() + " x" + count)
                : entry;
    }

    private List<PluginTileItem> getItemsForEntry(MenuEntry entry) {
        var wv = plugin.getClient().getWorldView(entry.getWorldViewId());
        var point = WorldPoint.fromScene(wv, entry.getParam0(), entry.getParam1(), wv.getPlane());
        return plugin.getTileItemIndex().findItem(point, entry.getIdentifier());
    }

    private String buildTargetText(PluginTileItem item, String baseTarget, Color color) {
        var start = baseTarget.lastIndexOf('>'); // check for WIDGET_TARGET_ON_GROUND_ITEM

        var text = baseTarget.substring(start > -1 ? start + 1 : 0);
        if (item.getQuantity() > 1) {
            text += " (" + abbreviate(item.getQuantity()) + ")";
        }

        var prefix = start > -1 ? baseTarget.substring(0, start + 1) : "";
        return prefix + wrapWithColorTag(text, color);
    }

    private static boolean isGroundItem(MenuEntry entry, boolean includeNonOptions) {
        var type = entry.getType();
        return type == MenuAction.GROUND_ITEM_FIRST_OPTION
                || type == MenuAction.GROUND_ITEM_SECOND_OPTION
                || type == MenuAction.GROUND_ITEM_THIRD_OPTION
                || type == MenuAction.GROUND_ITEM_FOURTH_OPTION
                || type == MenuAction.GROUND_ITEM_FIFTH_OPTION
                || includeNonOptions && type == MenuAction.WIDGET_TARGET_ON_GROUND_ITEM
                || includeNonOptions && type == MenuAction.EXAMINE_ITEM_GROUND;
    }

    private static boolean isGroundItem(MenuEntry entry) {
        return isGroundItem(entry, true);
    }

    // The results of a menu entry lookup are "indeterminate" if the item was stackable, and we found more than one.
    // This limits what we can do in menu entry ops because we do not know what each menu entry actually points to
    // when clicked (e.g. we cannot reliably display the quantity that will be taken).
    private static boolean isIndeterminate(List<PluginTileItem> items) {
        return items.isEmpty() || items.size() > 1 && items.get(0).isStackable();
    }

    private static String entrySlug(MenuEntry entry) {
        return entry.getType().toString() + entry.getIdentifier() + entry.getParam0() + entry.getParam1();
    }

    private boolean isHidden(PluginTileItem item) {
        var display = plugin.getDisplayIndex().get(item);
        return display != null && display.isHidden();
    }
}
