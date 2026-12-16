package com.ledgerpilot.knowledge;

import java.util.*;
import java.util.function.Function;

/** Structure fixes hard boundaries. BGE-M3 only helps choose boundaries inside a section. */
final class KnowledgeHierarchyChunks {
  record Parent(
      int ordinal,
      String section,
      String locator,
      String body,
      List<KnowledgeStructure.Unit> units) {}

  record Child(int ordinal, int parent, int firstUnit, int lastUnit, String body) {}

  record Layout(List<Parent> parents, List<Child> children) {}

  private static final int PARENT_TARGET = 1000;
  private static final int PARENT_MAX = 1500;
  private static final int CHILD_MIN = 150;
  private static final int CHILD_MAX = 350;
  private static final double PARENT_SIMILARITY = .52;
  private static final double CHILD_SIMILARITY = .56;

  private KnowledgeHierarchyChunks() {}

  static Layout build(String content, String kind, Function<List<String>, List<double[]>> encoder) {
    var units = KnowledgeStructure.parse(content, kind);
    if (units.isEmpty()) return new Layout(List.of(), List.of());
    var vectors =
        units.size() > 1
            ? encoder.apply(units.stream().map(KnowledgeStructure.Unit::text).toList())
            : List.<double[]>of();
    var parents = new ArrayList<Parent>();
    var group = new ArrayList<KnowledgeStructure.Unit>();
    int size = 0;
    for (var unit : units) {
      if (!group.isEmpty()) {
        var prev = group.getLast();
        boolean section = !prev.section().equals(unit.section());
        boolean longEnough = size >= PARENT_TARGET;
        boolean lowAffinity =
            size >= 800 && similarity(vectors, prev.ordinal(), unit.ordinal()) < PARENT_SIMILARITY;
        if (section
            || longEnough
            || size + unit.text().length() + 2 > PARENT_MAX
            || lowAffinity
            || group.size() >= 12) {
          parent(parents, group);
          group.clear();
          size = 0;
        }
      }
      group.add(unit);
      size += unit.text().length() + 2;
    }
    if (!group.isEmpty()) parent(parents, group);
    var children = new ArrayList<Child>();
    for (var parent : parents) children(parent, vectors, children);
    return new Layout(List.copyOf(parents), List.copyOf(children));
  }

  private static void parent(List<Parent> parents, List<KnowledgeStructure.Unit> units) {
    var first = units.getFirst();
    var last = units.getLast();
    String locator = first.locator();
    if (first.ordinal() != last.ordinal()) {
      String trailing = last.locator();
      if (!last.section().isBlank() && trailing.startsWith(last.section() + " · "))
        trailing = trailing.substring(last.section().length() + 3);
      locator += " 至 " + trailing;
    }
    parents.add(
        new Parent(
            parents.size() + 1,
            first.section(),
            locator,
            String.join("\n\n", units.stream().map(KnowledgeStructure.Unit::text).toList()),
            List.copyOf(units)));
  }

  private static void children(Parent parent, List<double[]> vectors, List<Child> children) {
    var buffer = new StringBuilder();
    int first = 0, last = 0;
    for (var unit : parent.units()) {
      String text = unit.text();
      var separate = text.length() > CHILD_MAX;
      boolean newGroup =
          !buffer.isEmpty()
              && (separate
                  || buffer.length() + text.length() + 2 > CHILD_MAX
                  || buffer.length() >= CHILD_MIN
                      && similarity(vectors, last, unit.ordinal()) < CHILD_SIMILARITY);
      if (newGroup) {
        add(children, parent, first, last, buffer.toString());
        buffer.setLength(0);
      }
      if (separate) {
        int start = 0;
        while (start < text.length()) {
          int end = KnowledgeStructure.boundary(text, start, text.length(), CHILD_MAX);
          add(children, parent, unit.ordinal(), unit.ordinal(), text.substring(start, end));
          start = end;
        }
        continue;
      }
      if (buffer.isEmpty()) first = unit.ordinal();
      else buffer.append("\n\n");
      buffer.append(text);
      last = unit.ordinal();
    }
    if (!buffer.isEmpty()) {
      var previous = children.isEmpty() ? null : children.getLast();
      if (buffer.length() < 80
          && previous != null
          && previous.parent() == parent.ordinal()
          && previous.body().length() + buffer.length() + 2 <= CHILD_MAX) {
        children.set(
            children.size() - 1,
            new Child(
                previous.ordinal(),
                previous.parent(),
                previous.firstUnit(),
                last,
                previous.body() + "\n\n" + buffer));
      } else add(children, parent, first, last, buffer.toString());
    }
  }

  private static void add(List<Child> children, Parent parent, int first, int last, String text) {
    children.add(new Child(children.size() + 1, parent.ordinal(), first, last, text));
  }

  private static double similarity(List<double[]> items, int a, int b) {
    if (items.isEmpty() || a < 1 || b < 1) return 1.0;
    double[] x = items.get(a - 1), y = items.get(b - 1);
    double dot = 0, xx = 0, yy = 0;
    for (int i = 0; i < x.length; i++) {
      dot += x[i] * y[i];
      xx += x[i] * x[i];
      yy += y[i] * y[i];
    }
    return xx == 0 || yy == 0 ? 1 : dot / Math.sqrt(xx * yy);
  }
}
