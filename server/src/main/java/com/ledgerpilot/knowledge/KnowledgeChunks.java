package com.ledgerpilot.knowledge;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** §5.8. Keep source paragraph numbers while slicing long paragraphs with overlap. */
@Component
final class KnowledgeChunks {
  record Chunk(int ordinal, String locator, String text) {}

  private static final Pattern HEADING =
      Pattern.compile("^(?:#{1,6}\\s+.+|第[一二三四五六七八九十百0-9]+[章节篇部]\\s*.*|[一二三四五六七八九十]+、.{1,65})$");
  private final int size;
  private final int overlap;

  KnowledgeChunks(
      @Value("${LP_RAG_CHUNK_CHARS:500}") int size,
      @Value("${LP_RAG_OVERLAP_CHARS:80}") int overlap) {
    if (size < 100 || size > 900 || overlap < 0 || overlap >= size / 2)
      throw new IllegalArgumentException("Invalid knowledge chunk configuration");
    this.size = size;
    this.overlap = overlap;
  }

  List<Chunk> split(String content) {
    var entries = new ArrayList<Chunk>();
    String section = "";
    String[] paragraphs = content.split("\\R", -1);
    for (int i = 0; i < paragraphs.length; i++) {
      String text = paragraphs[i].strip();
      if (text.isEmpty()) continue;
      if (HEADING.matcher(text).matches()) section = prefix(text, 100);
      String locator = (section.isEmpty() ? "" : section + " · ") + "第 " + (i + 1) + " 段";
      for (int start = 0; start < text.length(); ) {
        int end = Math.min(text.length(), start + size);
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
        entries.add(new Chunk(entries.size() + 1, locator, text.substring(start, end)));
        if (end == text.length()) break;
        start = end - overlap;
        if (Character.isLowSurrogate(text.charAt(start))) start--;
      }
    }
    return entries;
  }

  private static String prefix(String text, int size) {
    return text.length() <= size ? text : text.substring(0, size);
  }

  // Bigrams supply a local lexical route for Chinese and preserve literal company terminology.
  static Set<String> terms(String text) {
    String normalized = text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ");
    Set<String> terms = new LinkedHashSet<>();
    for (String token : normalized.split(" ")) {
      int[] code = token.codePoints().toArray();
      for (int i = 0; i < code.length - 1; i++) terms.add(new String(code, i, 2));
      if (code.length == 1) terms.add(token);
    }
    return terms;
  }
}
