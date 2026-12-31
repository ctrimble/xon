package com.xiantrimble.xon;

import com.xiantrimble.xon.XonWriter.Layout;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Prints what the Java version makes of many documents, one JSON object to a line, for the
 * tools to match. It uses the Java project's own test classes, so it sits in their
 * package. See the README for how to run it.
 *
 *   random FROM TO [full]   random documents, laid out well, badly, with odd line breaks, and with mistakes
 *   given FILE [full]       documents from a file, one to a line, with \n for a line break
 */
final class Vectors {

  private static final String[] MISTAKES = {"{", "}", "\"", "\\", " ", "\n", "=", "!", "%", "&", ";",
      "<", ">", "/", "#", "x", ":", ",", "[", "]", "-", "--", "?", "?>", "'", "\r", "\r\n", "\n\r", "\t", "\u0000",
      "\u0001", "\u0085", "\u2028", "\ufffe", "\ufeff", "\\u0041", "\\ud83d", "\\n", "\\b", "&lt;", "&#1;",
      "&#x41;", "&ext;", "&int;", "[ &ext ]", "# \"c\"", "/* c */", "// c\n", "//", "/*", "*/", "/**/", "*\\/", " /* c\n d */ ", "/* [ */", "// \"", "a", "!document", "?p \"d\"", "<?p", "<?p d?>", "<?", "<?xml", " <?xml version=\"1.0\"?> ", "%p", "&%p", "&ext", "x=", "p:y", " a=\"1\"", "xmlns=\"\"", "xmlns:p=\"\"",
      "<!DOCTYPE a>", "<!DOCTYPE a [", "]>", "<!ELEMENT a ANY>", "<!ELEMENT", "<!ATTLIST a b ", " c CDATA '1'", "<!ENTITY e 'x'>", "<!ENTITY % ",
      "%p;", "&%p;", "&e", "&lt", "&#169;", "<!", "<![", "<!-- c -->", "!doctype a [", "!entity e \"x\"", "#IMPLIED", "CDATA", "SYSTEM", "'x'", "NDATA n",
      "]]>", "<!--", "-->", "<a>", "</a>", "\u00e9", "\u4e2d", "\n\n", "\r\r ", "\n\n\"\\n\"\n", "\n\n\"\"\n\n", "\n \n /* c */", "(", ")", "|", "*"};

  private static PrintStream out;
  private static boolean full;

  private interface Work {
    String run() throws Exception;
  }

  public static void main(String[] args) throws Exception {
    out = new PrintStream(new java.io.BufferedOutputStream(System.out, 1 << 16), false, "UTF-8");
    full = args[args.length - 1].equals("full");
    switch (args[0]) {
      case "random" -> {
        for (long seed = Long.parseLong(args[1]); seed < Long.parseLong(args[2]); seed++) {
          random(seed);
        }
      }
      case "given" -> {
        for (String line : Files.readAllLines(Path.of(args[1]))) {
          if (!line.isBlank() && !line.startsWith("//")) {
            xon(unescaped(line), "given");
          }
        }
      }
    }
    out.flush();
  }

  /** Java's escapes, and those with four hexadecimal digits as well. */
  private static String unescaped(String line) {
    return java.util.regex.Pattern.compile("\\\\u([0-9A-Fa-f]{4})").matcher(line).replaceAll(m ->
        java.util.regex.Matcher.quoteReplacement(
            String.valueOf((char) Integer.parseInt(m.group(1), 16)))).translateEscapes();
  }

  private static void random(long seed) throws Exception {
    Random random = new Random(seed * 7919 + 1);
    StringWriter plain = new StringWriter();
    XonWriter writer = new XonWriter(
        plain, random.nextInt(4) == 0 ? Layout.MINIFIED : Layout.INDENTED);
    writer.setStyle(style(random));
    RandomDocument.send(seed, writer);
    xon(plain.toString(), "seed " + seed);

    StringWriter messy = new StringWriter();
    RandomDocument.send(seed, new MessyWriter(seed, messy));
    xon(messy.toString(), "seed " + seed + " messy");
    xon(breaks(messy.toString(), random), "seed " + seed + " line breaks");
    xon(breaks(plain.toString(), random), "seed " + seed + " plain line breaks");

    for (int i = 0; i < 6; i++) {
      xon(mistake(plain.toString(), random), "seed " + seed + " mistake " + i);
      xon(mistake(messy.toString(), random), "seed " + seed + " messy mistake " + i);
    }
  }

  /** The document with other line breaks, all of one kind or each of its own. */
  private static String breaks(String document, Random random) {
    String[] kinds = {"\r", "\n", "\r\n", "\n\r"};
    int all = random.nextInt(kinds.length + 1);
    StringBuilder s = new StringBuilder();
    for (char c : document.replace("\r\n", "\n").toCharArray()) {
      s.append(c == '\n' ? kinds[all < kinds.length ? all : random.nextInt(kinds.length)] : c);
    }
    return s.toString();
  }

  private static Style style(Random random) {
    int[] widths = {Style.ONE_LINE, Style.OWN_LINES, 10, 25, 40, 60, 100};
    String[] indents = {"  ", "    ", "\t"};
    return new Style(indents[random.nextInt(3)], widths[random.nextInt(widths.length)],
        random.nextBoolean(), indents[random.nextInt(3)]);
  }

  private static String mistake(String document, Random random) {
    StringBuilder s = new StringBuilder(document);
    for (int n = 1 + random.nextInt(2); n > 0; n--) {
      int at = random.nextInt(s.length() + 1);
      int end = Math.min(s.length(), at + 1 + random.nextInt(3));
      switch (random.nextInt(4)) {
        case 0 -> s.delete(at, end);
        case 1 -> s.replace(at, end, MISTAKES[random.nextInt(MISTAKES.length)]);
        case 2 -> s.insert(at, s.substring(at, Math.min(s.length(), at + random.nextInt(30))));
        default -> s.insert(at, MISTAKES[random.nextInt(MISTAKES.length)]);
      }
    }
    return s.toString();
  }

  private static void xon(String document, String name) {
    Map<String, String> results = new LinkedHashMap<>();
    results.put("events", result(() -> events(Documents.xonEvents(document))));
    results.put("format", result(() -> write(w -> Saxes.format(text(document), w), Layout.INDENTED, null)));
    print("xon", name, document, results);
  }

  private interface Conversion {
    void run(XonWriter writer) throws IOException, SAXException;
  }

  private static String write(Conversion conversion, Layout layout, Integer width) throws Exception {
    StringWriter result = new StringWriter();
    XonWriter writer = new XonWriter(result, layout);
    if (width != null) {
      writer.setAttributeWidth(width);
    }
    conversion.run(writer);
    return result.toString();
  }

  private static InputSource text(String document) {
    return new InputSource(new StringReader(document));
  }

  private static String events(List<String> events) {
    return String.join("\n", events);
  }

  /** The result, or its hash, or a mistake after an exclamation mark, with where it is. */
  private static String result(Work work) {
    try {
      String result = work.run();
      return full ? "=" + result : "#" + hash(result);
    } catch (SAXParseException e) {
      return "!" + e.getLineNumber() + ":" + e.getColumnNumber() + ": " + e.getMessage();
    } catch (Exception e) {
      return "!" + e.getMessage();
    }
  }

  private static String hash(String s) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_16LE));
      return HexFormat.of().formatHex(digest, 0, 8);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static void print(String kind, String name, String input, Map<String, String> results) {
    StringBuilder line = new StringBuilder("{\"kind\":").append(json(kind))
        .append(",\"name\":").append(json(name));
    if (input != null) {
      line.append(",\"input\":").append(json(input));
    }
    line.append(",\"results\":{");
    results.forEach((op, result) -> line.append(line.charAt(line.length() - 1) == '{' ? "" : ",")
        .append(json(op)).append(':').append(json(result)));
    out.print(line.append("}}\n"));
  }

  private static String json(String s) {
    StringBuilder j = new StringBuilder("\"");
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c < 0x20 || c > 0x7e || c == '"' || c == '\\') {
        j.append(String.format("\\u%04x", (int) c));
      } else {
        j.append(c);
      }
    }
    return j.append('"').toString();
  }
}
