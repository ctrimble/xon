package com.xiantrimble.xon;

import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Takes one character out of real files, repairs them, and counts how often the original comes back.
 * Run it with a folder of XML files, and perhaps a file to write every case to, as lines of JSON. With
 * only that second file, given as {@code cases=file}, the cases are small mistakes at every place of
 * small documents.
 */
final class Recovery {

  private static final String[] REMOVED = {"]", "\"", "["};
  private static final int CASES = Integer.getInteger("cases", 300);

  private Recovery() {}

  public static void main(String[] args) throws Exception {
    if (args[0].startsWith("cases=")) {
      smallCases(args[0].substring(6));
      return;
    }
    List<String> documents = documents(Path.of(args[0]));
    try (PrintStream cases = args.length > 1
        ? new PrintStream(args[1], StandardCharsets.UTF_8) : null) {
      for (String removed : REMOVED) {
        int[] counts = new int[4];
        Random random = new Random(1);
        for (int i = 0; i < CASES; i++) {
          String xon = documents.get(random.nextInt(documents.size()));
          List<Integer> places = places(xon, removed.charAt(0));
          if (places.isEmpty()) {
            continue;
          }
          int at = places.get(random.nextInt(places.size()));
          String broken = xon.substring(0, at) + xon.substring(at + 1);
          List<String> repairs = new ArrayList<>();
          String repaired = repair(broken, repairs);
          counts[0]++;
          boolean same = Documents.xonEvents(repaired).equals(Documents.xonEvents(xon));
          counts[1] += same ? 1 : 0;
          counts[2] += repairs.size();
          if (cases != null && broken.length() < 20_000) {
            print(cases, broken, repaired, repairs);
          }
        }
        System.out.printf("%s removed: %d cases, %d come back the same, %.2f repairs each%n",
            removed, counts[0], counts[1], (double) counts[2] / counts[0]);
      }
    }
  }

  private static void print(
      PrintStream out, String broken, String repaired, List<String> places) {
    out.println("{\"broken\":" + json(broken) + ",\"repaired\":" + json(repaired) + ",\"places\":["
        + String.join(",", places.stream().map(Recovery::json).toList()) + "]}");
  }

  private static void smallCases(String file) throws Exception {
    try (PrintStream out = new PrintStream(file, StandardCharsets.UTF_8)) {
      for (String xon : BestEffortTest.SMALL) {
        for (String broken : BestEffortTest.mistakes(xon)) {
          if (broken.indexOf('\uffff') < 0 && broken.indexOf('\ud83d') < 0) {
            List<String> places = new ArrayList<>();
            print(out, broken, repair(broken, places), places);
          }
        }
      }
    }
  }

  private static String json(String s) {
    return XonWriter.quoted(s, true).replace("\u2028", "\\u2028");
  }

  static String repair(String xon, List<String> places) throws IOException, SAXException {
    StringWriter out = new StringWriter();
    XMLReader reader = Saxes.xonReader();
    reader.setFeature(XonReader.LAYOUT, false);
    reader.setFeature(XonReader.BEST_EFFORT, true);
    Saxes.connect(reader, new XonWriter(out, XonWriter.Layout.INDENTED));
    reader.setErrorHandler(new DefaultHandler2() {
      @Override
      public void error(SAXParseException e) {
        places.add(e.getLineNumber() + ":" + e.getColumnNumber());
      }
    });
    reader.parse(Documents.text(xon));
    return out.toString();
  }

  private static List<String> documents(Path folder) throws IOException {
    List<Path> files;
    try (Stream<Path> tree = Files.walk(folder)) {
      files = tree.filter(f -> f.toString().matches(".*\\.(xml|pom|svg|xsl|xsd|xhtml)"))
          .filter(Files::isRegularFile).sorted().toList();
    }
    List<String> documents = new ArrayList<>();
    for (int i = 0; i < files.size(); i += Math.max(1, files.size() / 400)) {
      if (Files.size(files.get(i)) < 200_000) {
        try {
          StringWriter out = new StringWriter();
          Saxes.toXon(new org.xml.sax.InputSource(files.get(i).toUri().toString()),
              new XonWriter(out, XonWriter.Layout.INDENTED), true);
          documents.add(out.toString());
        } catch (SAXException e) {
          // Not XML, whatever its name says.
        }
      }
    }
    return documents;
  }

  /** Where the character is part of the structure, not of a string. */
  private static List<Integer> places(String xon, char wanted) {
    List<Integer> places = new ArrayList<>();
    boolean inString = false;
    for (int i = 0; i < xon.length(); i++) {
      char c = xon.charAt(i);
      if (c == wanted && (c == '"' || !inString)) {
        places.add(i);
      }
      if (c == '\\' && inString) {
        i++;
      } else if (c == '"') {
        inString = !inString;
      }
    }
    return places;
  }
}
