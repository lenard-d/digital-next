/*
 * Copyright (c) 2026 Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static de.neemann.digital.draw.shapes.GenericShape.SIZE;

/**
 * Places all parts from scratch in layers from the inputs to the outputs (the method of Sugiyama):
 * find the layers, order each layer with few crossings, then line up the pins.
 * Parts without a connection to each other become separate groups, one below the other.
 */
final class TidyLayers {
    private static final int SWEEPS = 16;
    private static final int GROUP_GAP = 3;

    private final TidyBoard board;
    private final List<TidyBoard.Block> blocks = new ArrayList<>();
    private final Map<TidyBoard.Block, Integer> layerOf = new HashMap<>();
    /** The new place of each block, as a move from its start. */
    private final Map<TidyBoard.Block, int[]> places = new LinkedHashMap<>();

    /** A part in a layer, or the way of a net through a layer if the part is null. */
    private static final class Item {
        private final TidyBoard.Block block;
        private final TidyBoard.Net net;
        private final int layer;
        /** Top and bottom in pixels, relative to the place of the item. */
        private final int top;
        private final int bottom;
        private final List<Link> links = new ArrayList<>();
        /** The place in grid steps. For a block it is the move from its start. */
        private double y;

        private Item(TidyBoard.Block block, TidyBoard.Net net, int layer) {
            this.block = block;
            this.net = net;
            this.layer = layer;
            top = block == null ? 0 : block.outline()[1];
            bottom = block == null ? 0 : block.outline()[3];
        }
    }

    /** A piece of a net between two neighbouring layers. */
    private static final class Link {
        private final Item from;
        private final int fromPin;
        private final Item to;
        private final int toPin;

        private Link(Item from, int fromPin, Item to, int toPin) {
            this.from = from;
            this.fromPin = fromPin;
            this.to = to;
            this.toPin = toPin;
        }

        private double startY() {
            return from.y + fromPin;
        }

        private double endY() {
            return to.y + toPin;
        }
    }

    TidyLayers(TidyBoard board) {
        this.board = board;
        board.dropLooseEnds();
        for (TidyBoard.Block block : board.blocks())
            if (block.isMovable() && block.terminals().stream().anyMatch(t -> t.net() != null))
                blocks.add(block);
    }

    private boolean hasFixedNeighbour() {
        return blocks.stream().flatMap(block -> block.terminals().stream())
                .filter(t -> t.net() != null)
                .anyMatch(t -> t.net().terminals().stream().anyMatch(other -> !other.block().isMovable()));
    }

    /**
     * Moves all parts to their new places. The nets of these parts lose their routes.
     *
     * @return false if there is no room, or if fixed parts or rectangles say where the parts belong
     */
    boolean place() {
        if (blocks.size() < 2 || board.hasFrames() || hasFixedNeighbour())
            return false;
        int left = Integer.MAX_VALUE;
        int top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE;
        for (TidyBoard.Block block : blocks) {
            left = Math.min(left, Math.floorDiv(block.outline()[0], SIZE));
            top = Math.min(top, Math.floorDiv(block.outline()[1], SIZE));
            right = Math.max(right, Math.floorDiv(block.outline()[2], SIZE) + 1);
        }
        List<int[]> boxes = new ArrayList<>();
        List<List<TidyBoard.Block>> groups = groups();
        for (List<TidyBoard.Block> group : groups)
            boxes.add(placeGroup(group));
        int width = right - left;
        for (int[] b : boxes)
            width = Math.max(width, b[2] - b[0]);
        // Fill rows with the groups, in the order of the drawing.
        int x = left;
        int y = top;
        int bottom = top;
        for (int i = 0; i < groups.size(); i++) {
            int[] b = boxes.get(i);
            if (x > left && x + b[2] - b[0] > left + width) {
                x = left;
                y = bottom + GROUP_GAP;
            }
            for (TidyBoard.Block block : groups.get(i)) {
                places.get(block)[0] += x - b[0];
                places.get(block)[1] += y - b[1];
            }
            x += b[2] - b[0] + GROUP_GAP;
            bottom = Math.max(bottom, y + b[3] - b[1]);
        }
        return board.replace(places, bottom + GROUP_GAP);
    }

    private List<List<TidyBoard.Block>> groups() {
        List<List<TidyBoard.Block>> groups = new ArrayList<>();
        Set<TidyBoard.Block> known = new HashSet<>();
        List<TidyBoard.Block> sorted = new ArrayList<>(blocks);
        sorted.sort(Comparator.<TidyBoard.Block>comparingInt(b -> b.outline()[1]).thenComparingInt(b -> b.outline()[0]));
        for (TidyBoard.Block start : sorted) {
            if (!known.add(start))
                continue;
            List<TidyBoard.Block> group = new ArrayList<>(List.of(start));
            for (int i = 0; i < group.size(); i++)
                for (TidyBoard.Block next : neighbours(group.get(i)))
                    if (known.add(next))
                        group.add(next);
            groups.add(group);
        }
        return groups;
    }

    private static Set<TidyBoard.Block> neighbours(TidyBoard.Block block) {
        Set<TidyBoard.Block> found = new LinkedHashSet<>();
        for (TidyBoard.Terminal t : block.terminals())
            if (t.net() != null)
                for (TidyBoard.Terminal o : t.net().terminals())
                    if (o.block().isMovable())
                        found.add(o.block());
        return found;
    }

    // ---------- one group ----------

    /** @return the box of the group in grid steps */
    private int[] placeGroup(List<TidyBoard.Block> group) {
        findLayers(group);
        List<List<Item>> layers = createItems(group);
        findOrder(layers);
        lineUp(layers);
        return findColumns(layers);
    }

    private Set<TidyBoard.Block> next(TidyBoard.Block block) {
        Set<TidyBoard.Block> found = new LinkedHashSet<>();
        for (TidyBoard.Terminal t : block.terminals())
            if (t.net() != null && isSource(t))
                for (TidyBoard.Terminal o : t.net().terminals())
                    if (o.block() != block && o.block().isMovable() && !isSource(o))
                        found.add(o.block());
        return found;
    }

    /** A net starts at its outputs. A net of tunnels or switches has none, there the side of the pin decides. */
    private static boolean isSource(TidyBoard.Terminal t) {
        if (t.net().terminals().stream().anyMatch(TidyBoard.Terminal::isOutput))
            return t.isOutput();
        return t.side() == TidyBoard.RIGHT || t.side() == TidyBoard.DOWN;
    }

    private void findLayers(List<TidyBoard.Block> group) {
        Map<TidyBoard.Block, Set<TidyBoard.Block>> next = new LinkedHashMap<>();
        Set<TidyBoard.Block> hasBefore = new HashSet<>();
        for (TidyBoard.Block b : group) {
            next.put(b, next(b));
            hasBefore.addAll(next.get(b));
        }
        List<TidyBoard.Block> starts = new ArrayList<>(group);
        starts.sort(Comparator.<TidyBoard.Block>comparingInt(b -> hasBefore.contains(b) ? 1 : 0)
                .thenComparingInt(b -> b.outline()[0]).thenComparingInt(b -> b.outline()[1]));
        // Lines that close a loop do not count.
        List<TidyBoard.Block> finished = new ArrayList<>();
        Map<TidyBoard.Block, Boolean> state = new HashMap<>();
        for (TidyBoard.Block b : starts)
            if (!state.containsKey(b))
                visit(b, next, state, finished);
        for (int i = finished.size() - 1; i >= 0; i--) {
            TidyBoard.Block b = finished.get(i);
            int layer = layerOf.computeIfAbsent(b, k -> 0);
            for (TidyBoard.Block n : next.get(b))
                layerOf.merge(n, layer + 1, Math::max);
        }
        int last = group.stream().mapToInt(layerOf::get).max().orElse(0);
        for (TidyBoard.Block b : finished)
            if (!hasBefore.contains(b) && !b.isInput() && !next.get(b).isEmpty())
                // A constant or a tunnel stands directly in front of its part.
                layerOf.put(b, next.get(b).stream().mapToInt(layerOf::get).min().orElse(1) - 1);
            else if (b.isOutput())
                layerOf.put(b, last);
        int first = group.stream().mapToInt(layerOf::get).min().orElse(0);
        for (TidyBoard.Block b : group)
            layerOf.merge(b, -first, Integer::sum);
    }

    private static void visit(TidyBoard.Block start, Map<TidyBoard.Block, Set<TidyBoard.Block>> next,
                              Map<TidyBoard.Block, Boolean> state, List<TidyBoard.Block> finished) {
        // Without recursion, because a chain of parts can be long.
        List<TidyBoard.Block> path = new ArrayList<>(List.of(start));
        state.put(start, false);
        while (!path.isEmpty()) {
            TidyBoard.Block b = path.get(path.size() - 1);
            next.get(b).removeIf(n -> Boolean.FALSE.equals(state.get(n)) && path.contains(n));
            TidyBoard.Block open = next.get(b).stream().filter(n -> !state.containsKey(n)).findFirst().orElse(null);
            if (open == null) {
                state.put(b, true);
                finished.add(b);
                path.remove(path.size() - 1);
            } else {
                state.put(open, false);
                path.add(open);
            }
        }
    }

    private List<List<Item>> createItems(List<TidyBoard.Block> group) {
        int count = group.stream().mapToInt(layerOf::get).max().orElse(0) + 1;
        List<List<Item>> layers = new ArrayList<>();
        for (int i = 0; i < count; i++)
            layers.add(new ArrayList<>());
        Map<TidyBoard.Block, Item> items = new HashMap<>();
        Set<TidyBoard.Net> nets = new LinkedHashSet<>();
        for (TidyBoard.Block b : group) {
            Item item = new Item(b, null, layerOf.get(b));
            item.y = b.dy();
            items.put(b, item);
            layers.get(item.layer).add(item);
            for (TidyBoard.Terminal t : b.terminals())
                if (t.net() != null)
                    nets.add(t.net());
        }
        for (TidyBoard.Net net : nets) {
            List<TidyBoard.Terminal> pins = new ArrayList<>(net.terminals());
            pins.removeIf(t -> !items.containsKey(t.block()));
            int first = pins.stream().mapToInt(t -> layerOf.get(t.block())).min().orElse(0);
            int last = pins.stream().mapToInt(t -> layerOf.get(t.block())).max().orElse(0);
            double middle = pins.stream().mapToInt(TidyBoard.Terminal::y).average().orElse(0);
            Item way = null;
            for (int l = first; l < last; l++) {
                Item nextWay = null;
                if (l + 1 < last) {
                    nextWay = new Item(null, net, l + 1);
                    nextWay.y = middle;
                    layers.get(l + 1).add(nextWay);
                }
                List<Object[]> from = ends(pins, items, l, way);
                List<Object[]> to = ends(pins, items, l + 1, nextWay);
                for (Object[] a : from)
                    for (Object[] b : to) {
                        Link link = new Link((Item) a[0], (Integer) a[1], (Item) b[0], (Integer) b[1]);
                        link.from.links.add(link);
                        link.to.links.add(link);
                    }
                way = nextWay;
            }
        }
        return layers;
    }

    private List<Object[]> ends(List<TidyBoard.Terminal> pins, Map<TidyBoard.Block, Item> items, int layer, Item way) {
        List<Object[]> ends = new ArrayList<>();
        if (way != null)
            ends.add(new Object[]{way, 0});
        for (TidyBoard.Terminal t : pins)
            if (layerOf.get(t.block()) == layer)
                ends.add(new Object[]{items.get(t.block()), t.startY()});
        return ends;
    }

    // ---------- order in the layers ----------

    private void findOrder(List<List<Item>> layers) {
        for (List<Item> layer : layers) {
            layer.sort(Comparator.comparingDouble(i -> i.y + (i.top + i.bottom) / 2.0 / SIZE));
            stack(layer);
        }
        List<List<Item>> best = copy(layers);
        int bestCrossings = crossings(layers);
        for (int sweep = 0; sweep < SWEEPS && bestCrossings > 0; sweep++) {
            boolean down = sweep % 2 == 0;
            for (int k = 1; k < layers.size(); k++) {
                List<Item> layer = layers.get(down ? k : layers.size() - 1 - k);
                Map<Item, Double> wish = new HashMap<>();
                for (Item item : layer)
                    wish.put(item, wish(item, down, !down));
                layer.sort(Comparator.comparingDouble(i -> wish.get(i) + (i.top + i.bottom) / 2.0 / SIZE));
                stack(layer);
            }
            int c = crossings(layers);
            if (c < bestCrossings) {
                bestCrossings = c;
                best = copy(layers);
            }
        }
        for (int i = 0; i < layers.size(); i++) {
            layers.set(i, best.get(i));
            stack(layers.get(i));
        }
    }

    private static List<List<Item>> copy(List<List<Item>> layers) {
        List<List<Item>> copy = new ArrayList<>();
        for (List<Item> layer : layers)
            copy.add(new ArrayList<>(layer));
        return copy;
    }

    /** The place where the pins of the item are level with the pins they are connected to. */
    private static double wish(Item item, boolean before, boolean after) {
        double[] wishes = item.links.stream().filter(l -> l.to == item ? before : after)
                .mapToDouble(l -> l.to == item ? l.startY() - l.toPin : l.endY() - l.fromPin).sorted().toArray();
        if (wishes.length == 0)
            return item.y;
        return (wishes[(wishes.length - 1) / 2] + wishes[wishes.length / 2]) / 2;
    }

    /** Puts the items below each other without a gap. */
    private static void stack(List<Item> layer) {
        for (int i = 1; i < layer.size(); i++)
            layer.get(i).y = layer.get(i - 1).y + distance(layer.get(i - 1), layer.get(i));
    }

    /** The smallest distance between the places of two items in grid steps. */
    private static int distance(Item above, Item below) {
        int gap = above.block == null || below.block == null ? SIZE / 2 : SIZE / 2 + 2;
        return Math.floorDiv(above.bottom + gap - below.top + SIZE - 1, SIZE);
    }

    private static int crossings(List<List<Item>> layers) {
        int count = 0;
        for (List<Item> layer : layers) {
            List<Link> links = new ArrayList<>();
            for (Item item : layer)
                for (Link l : item.links)
                    if (l.from == item)
                        links.add(l);
            for (int i = 0; i < links.size(); i++)
                for (int k = 0; k < i; k++)
                    if ((links.get(i).startY() - links.get(k).startY()) * (links.get(i).endY() - links.get(k).endY()) < 0)
                        count++;
        }
        return count;
    }

    // ---------- places ----------

    private static void lineUp(List<List<Item>> layers) {
        for (int sweep = 0; sweep < SWEEPS; sweep++) {
            boolean down = sweep % 2 == 0;
            boolean both = sweep >= SWEEPS - 4;
            for (int k = 0; k < layers.size(); k++) {
                List<Item> layer = layers.get(down ? k : layers.size() - 1 - k);
                double[] wishes = layer.stream().mapToDouble(i -> wish(i, both || down, both || !down)).toArray();
                moveTo(layer, wishes);
            }
        }
        for (List<Item> layer : layers) {
            Item above = null;
            for (Item item : layer) {
                item.y = Math.round(item.y);
                if (above != null)
                    item.y = Math.max(item.y, above.y + distance(above, item));
                above = item;
            }
        }
    }

    /** Finds the places closest to the wishes that keep order and distance. Items that would collide share a middle. */
    private static void moveTo(List<Item> layer, double[] wishes) {
        int n = layer.size();
        double[] offset = new double[n];
        for (int i = 1; i < n; i++)
            offset[i] = offset[i - 1] + distance(layer.get(i - 1), layer.get(i));
        double[] sum = new double[n];
        int[] size = new int[n];
        int groups = 0;
        for (int i = 0; i < n; i++) {
            sum[groups] = wishes[i] - offset[i];
            size[groups++] = 1;
            while (groups > 1 && sum[groups - 2] / size[groups - 2] > sum[groups - 1] / size[groups - 1]) {
                sum[groups - 2] += sum[groups - 1];
                size[groups - 2] += size[groups - 1];
                groups--;
            }
        }
        for (int g = 0, i = 0; g < groups; g++)
            for (int k = 0; k < size[g]; k++, i++)
                layer.get(i).y = sum[g] / size[g] + offset[i];
    }

    private int[] findColumns(List<List<Item>> layers) {
        int[] box = {0, Integer.MAX_VALUE, 0, Integer.MIN_VALUE};
        int x = 0;
        for (List<Item> layer : layers) {
            int width = 0;
            for (Item item : layer)
                if (item.block != null)
                    width = Math.max(width, right(item.block) - left(item.block));
            // One column for each net that changes its row on the way to the next layer.
            Set<Object> bends = new HashSet<>();
            for (Item item : layer) {
                for (Link l : item.links)
                    if (l.from == item && l.startY() != l.endY())
                        bends.add(Arrays.asList(item, l.fromPin));
                if (item.block == null)
                    continue;
                // Inputs line up at their pins.
                boolean pinsRight = item.block.terminals().stream().allMatch(t -> t.side() == TidyBoard.RIGHT);
                int dx = pinsRight ? x + width - right(item.block) : x - left(item.block);
                places.put(item.block, new int[]{dx, (int) item.y});
                box[1] = Math.min(box[1], (int) item.y + Math.floorDiv(item.top, SIZE));
                box[3] = Math.max(box[3], (int) item.y + Math.floorDiv(item.bottom, SIZE) + 1);
            }
            box[2] = x + width;
            x += width + 2 + bends.size();
        }
        return box;
    }

    private static int left(TidyBoard.Block block) {
        return Math.floorDiv(block.outline()[0], SIZE);
    }

    private static int right(TidyBoard.Block block) {
        return Math.floorDiv(block.outline()[2] + SIZE - 1, SIZE);
    }
}
