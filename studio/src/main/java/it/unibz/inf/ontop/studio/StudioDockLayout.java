package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

/**
 * Tab groups and split tree adapted from Orca's tab-group-layout-tree.ts and
 * tab-group-moves.ts. Edge hit testing follows its tab-drop-zone.ts.
 * See third-party/ORCA-LICENSE.txt.
 */
final class StudioDockLayout {
    static final Set<String> VIEWS = Set.of("ontology", "business", "design", "setup", "workbench", "orders",
            "inventory", "automation", "agent", "assistant", "history");

    enum Zone {
        CENTER, LEFT, RIGHT, UP, DOWN;

        boolean horizontal() { return this == LEFT || this == RIGHT; }
        boolean first() { return this == LEFT || this == UP; }
    }

    static final class Tab {
        final UUID workspace;
        final String view;

        Tab(UUID workspace, String view) {
            this.workspace = Objects.requireNonNull(workspace);
            if (!VIEWS.contains(view)) throw new IllegalArgumentException("Unknown Studio view");
            this.view = view;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Tab)) return false;
            Tab tab = (Tab) other;
            return workspace.equals(tab.workspace) && view.equals(tab.view);
        }

        @Override public int hashCode() { return Objects.hash(workspace, view); }
    }

    interface Node {}

    static final class Leaf implements Node {
        final UUID group;
        Leaf(UUID group) { this.group = group; }
    }

    static final class Split implements Node {
        final boolean horizontal;
        final Node first;
        final Node second;
        double ratio;

        Split(boolean horizontal, Node first, Node second, double ratio) {
            this.horizontal = horizontal;
            this.first = first;
            this.second = second;
            this.ratio = ratio;
        }
    }

    static final class Group {
        final UUID id;
        final List<Tab> tabs = new ArrayList<>();
        Tab selected;

        Group(UUID id) { this.id = id; }

        void insert(Tab tab, int index) {
            tabs.add(Math.max(0, Math.min(index, tabs.size())), tab);
            selected = tab;
        }

        void remove(Tab tab) {
            int index = tabs.indexOf(tab);
            tabs.remove(index);
            if (tab.equals(selected)) selected = tabs.isEmpty() ? null : tabs.get(Math.min(index, tabs.size() - 1));
        }
    }

    private final Map<UUID, Group> groups = new LinkedHashMap<>();
    private Node root;
    private UUID active;

    StudioDockLayout() { resetEmpty(); }

    Node root() { return root; }
    Group group(UUID id) { return groups.get(id); }
    UUID activeGroup() { return active; }
    Tab selected() { return group(active).selected; }
    boolean contains(Tab tab) { return containing(tab) != null; }

    List<Tab> visible() {
        var tabs = new ArrayList<Tab>();
        for (Group group : groups.values()) if (group.selected != null) tabs.add(group.selected);
        return tabs;
    }

    Set<UUID> openWorkspaces() {
        var ids = new HashSet<UUID>();
        for (Group group : groups.values()) for (Tab tab : group.tabs) ids.add(tab.workspace);
        return ids;
    }

    void open(Tab tab) {
        var existing = containing(tab);
        if (existing == null) group(active).insert(tab, group(active).tabs.size());
        else select(existing.id, tab);
    }

    boolean select(UUID group, Tab tab) {
        var target = groups.get(group);
        if (target == null || tab != null && !target.tabs.contains(tab)) return false;
        boolean changed = !group.equals(active) || tab != null && !tab.equals(target.selected);
        active = group;
        if (tab != null) target.selected = tab;
        return changed;
    }

    void close(Tab tab) {
        var from = containing(tab);
        if (from == null) return;
        from.remove(tab);
        if (from.tabs.isEmpty()) collapse(from);
    }

    boolean move(Tab tab, UUID targetId, Zone zone, int index) {
        var from = containing(tab);
        var target = groups.get(targetId);
        if (from == null || target == null) return false;
        if (zone != Zone.CENTER && from == target && from.tabs.size() == 1) return false;
        int oldIndex = from.tabs.indexOf(tab);
        if (from == target && zone == Zone.CENTER) {
            if (oldIndex < index) index--;
            if (oldIndex == index) return false;
        }

        Group destination = target;
        if (zone != Zone.CENTER && !target.tabs.isEmpty()) {
            destination = new Group(UUID.randomUUID());
            groups.put(destination.id, destination);
            var added = new Leaf(destination.id);
            var existing = new Leaf(target.id);
            var split = new Split(zone.horizontal(), zone.first() ? added : existing,
                    zone.first() ? existing : added, .5);
            root = replace(root, target.id, split);
            index = 0;
        }
        from.remove(tab);
        destination.insert(tab, index);
        active = destination.id;
        if (from != destination && from.tabs.isEmpty()) collapse(from);
        return true;
    }

    /** Orca's center merge zone and its left/right preference in the corners. */
    static Zone dropZone(Rectangle body, Point point) {
        double x = point.x - body.x;
        double y = point.y - body.y;
        double edgeX = body.width * .1;
        double edgeY = body.height * .1;
        if (x > edgeX && x < body.width - edgeX && y > edgeY && y < body.height - edgeY) return Zone.CENTER;
        if (x < body.width / 3.0) return Zone.LEFT;
        if (x > body.width * 2 / 3.0) return Zone.RIGHT;
        return y < body.height / 2.0 ? Zone.UP : Zone.DOWN;
    }

    private Group containing(Tab tab) {
        for (Group group : groups.values()) if (group.tabs.contains(tab)) return group;
        return null;
    }

    private void collapse(Group group) {
        if (groups.size() == 1) return;
        groups.remove(group.id);
        Node sibling = sibling(root, group.id);
        root = remove(root, group.id);
        if (group.id.equals(active)) active = firstGroup(sibling == null ? root : sibling);
    }

    private void resetEmpty() {
        groups.clear();
        active = UUID.randomUUID();
        groups.put(active, new Group(active));
        root = new Leaf(active);
    }

    private static UUID firstGroup(Node node) {
        return node instanceof Leaf ? ((Leaf) node).group : firstGroup(((Split) node).first);
    }

    private static Node sibling(Node node, UUID group) {
        if (node instanceof Leaf) return null;
        var split = (Split) node;
        if (split.first instanceof Leaf && ((Leaf) split.first).group.equals(group)) return split.second;
        if (split.second instanceof Leaf && ((Leaf) split.second).group.equals(group)) return split.first;
        Node candidate = sibling(split.first, group);
        return candidate == null ? sibling(split.second, group) : candidate;
    }

    private static Node replace(Node node, UUID group, Node replacement) {
        if (node instanceof Leaf) return ((Leaf) node).group.equals(group) ? replacement : node;
        var split = (Split) node;
        return new Split(split.horizontal, replace(split.first, group, replacement), replace(split.second, group, replacement), split.ratio);
    }

    private static Node remove(Node node, UUID group) {
        if (node instanceof Leaf) return ((Leaf) node).group.equals(group) ? null : node;
        var split = (Split) node;
        Node first = remove(split.first, group);
        Node second = remove(split.second, group);
        if (first == null) return second;
        if (second == null) return first;
        return new Split(split.horizontal, first, second, split.ratio);
    }

    ObjectNode save() {
        var result = JSON.createObjectNode().put("activeGroupId", active.toString());
        result.set("tree", saveNode(root));
        var array = result.putArray("groups");
        for (Group group : groups.values()) {
            var value = array.addObject().put("id", group.id.toString());
            var tabs = value.putArray("tabs");
            group.tabs.forEach(tab -> tabs.addObject().put("workspace", tab.workspace.toString()).put("view", tab.view));
            value.put("selected", group.tabs.indexOf(group.selected));
        }
        return result;
    }

    private static ObjectNode saveNode(Node node) {
        if (node instanceof Leaf) return JSON.createObjectNode().put("type", "leaf").put("groupId", ((Leaf) node).group.toString());
        var split = (Split) node;
        var value = JSON.createObjectNode().put("type", "split").put("direction", split.horizontal ? "horizontal" : "vertical")
                .put("ratio", split.ratio);
        value.set("first", saveNode(split.first));
        value.set("second", saveNode(split.second));
        return value;
    }

    static StudioDockLayout load(JsonNode saved, Set<UUID> knownWorkspaces) {
        var layout = new StudioDockLayout();
        if (!saved.isObject() || !saved.path("groups").isArray() || saved.path("groups").size() > 96) return layout;
        layout.groups.clear();
        Set<Tab> seen = new HashSet<>();
        for (JsonNode item : saved.path("groups")) {
            UUID id = UUID.fromString(item.path("id").asText());
            var group = new Group(id);
            if (layout.groups.put(id, group) != null || !item.path("tabs").isArray() || item.path("tabs").size() > 192) {
                throw new IllegalArgumentException("Invalid saved tab group");
            }
            for (JsonNode tab : item.path("tabs")) {
                UUID workspace = UUID.fromString(tab.path("workspace").asText());
                String view = tab.path("view").asText();
                if (!knownWorkspaces.contains(workspace) || !VIEWS.contains(view)) continue;
                Tab key = new Tab(workspace, view);
                if (seen.add(key)) group.tabs.add(key);
            }
            int selected = item.path("selected").asInt();
            if (!group.tabs.isEmpty()) group.selected = group.tabs.get(Math.max(0, Math.min(selected, group.tabs.size() - 1)));
        }
        Set<UUID> visited = new HashSet<>();
        layout.root = layout.loadNode(saved.path("tree"), visited, 0);
        if (layout.root == null) { layout.resetEmpty(); return layout; }
        layout.groups.entrySet().removeIf(entry -> !visited.contains(entry.getKey()) || entry.getValue().tabs.isEmpty());
        UUID active = UUID.fromString(saved.path("activeGroupId").asText());
        layout.active = layout.groups.containsKey(active) ? active : firstGroup(layout.root);
        return layout;
    }

    private Node loadNode(JsonNode saved, Set<UUID> visited, int depth) {
        if (depth > 48) throw new IllegalArgumentException("Saved splits are nested too deeply");
        if ("leaf".equals(saved.path("type").asText())) {
            UUID id = UUID.fromString(saved.path("groupId").asText());
            var group = groups.get(id);
            return visited.add(id) && group != null && !group.tabs.isEmpty() ? new Leaf(id) : null;
        }
        if (!"split".equals(saved.path("type").asText())) throw new IllegalArgumentException("Invalid saved split");
        var first = loadNode(saved.path("first"), visited, depth + 1);
        var second = loadNode(saved.path("second"), visited, depth + 1);
        if (first == null) return second;
        if (second == null) return first;
        double ratio = saved.path("ratio").asDouble(.5);
        return new Split("horizontal".equals(saved.path("direction").asText()), first, second,
                Double.isFinite(ratio) ? Math.max(.05, Math.min(.95, ratio)) : .5);
    }
}
