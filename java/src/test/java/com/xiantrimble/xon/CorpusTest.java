package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import com.xiantrimble.xon.Documents.Parser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Runs every XML file under a folder of yours through the loop, skipping those the parser itself
 * doesn't accept: {@code mvn test -Dcorpus=/path/to/files}.
 */
@EnabledIfSystemProperty(named = "corpus", matches = ".+")
class CorpusTest {

  @ParameterizedTest
  @EnumSource(Parser.class)
  void everyFile(Parser parser) throws Exception {
    List<Path> files;
    try (Stream<Path> tree = Files.walk(Path.of(System.getProperty("corpus")))) {
      files = tree.filter(Files::isRegularFile).filter(f -> f.toString().matches(".*\\.(xml|pom|svg|xsl|xsd|xhtml)")).sorted().toList();
    }
    int rejected = 0;
    int same = 0;
    List<String> refused = new ArrayList<>();
    List<String> different = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (Path file : files) {
      if (!seen.add(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))) {
        continue;
      }
      List<String> original;
      try {
        original = Documents.xmlEvents(parser, source(file));
      } catch (SAXException | IOException e) {
        rejected++;
        continue;
      }
      try {
        String xon = Documents.xmlToXon(parser, source(file), Layout.INDENTED);
        String xml = Documents.xonToXml(xon);
        boolean ok = original.equals(Documents.xonEvents(xon))
            && original.equals(Documents.xmlEvents(parser, Documents.text(xml)))
            && xon.equals(Documents.xmlToXon(parser, Documents.text(xml), Layout.INDENTED))
            && xon.equals(copy(xon)) && loops(file);
        measure(file);
        if (ok) {
          same++;
        } else {
          different.add(file.toString());
        }
      } catch (SAXException e) {
        refused.add(file + ": " + e.getMessage());
      }
    }
    System.out.printf("%s: %d different files, %d not accepted by the parser, %d same, %d refused, %d differ%n",
        parser, seen.size(), rejected, same, refused.size(), different.size());
    System.out.printf("%s: of %,d tags with two or more attributes, %,d keep their line breaks when"
        + " guessed and %,d by default%n", parser, tags, guessed, byDefault);
    System.out.printf("%s: in the %d files that break any, of %,d tags, %,d when guessed and %,d by"
        + " default%n", parser, brokenFiles, brokenTags, brokenGuessed, brokenByDefault);
    refused.forEach(f -> System.out.println("  refused " + f));
    different.forEach(f -> System.out.println("  differs " + f));
    assertTrue(different.isEmpty());
  }

  /** With the style guessed at every step, both formats settle after the first pass. */
  private static boolean loops(Path file) throws Exception {
    String xon = xon(source(file));
    byte[] xml = xml(xon);
    return xon.equals(xon(new InputSource(new ByteArrayInputStream(xml))))
        && Arrays.equals(xml, xml(xon)) && xon.equals(copy(xon)) && xon.equals(format(xon))
        && BestEffortTest.everything(xon, false).equals(BestEffortTest.everything(xon, true));
  }

  private static String xon(InputSource xml) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXon(xml, new XonWriter(out, Layout.INDENTED), true);
    return out.toString();
  }

  private static byte[] xml(String xon) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Saxes.toXml(Documents.text(xon), new XmlWriter(out), true);
    return out.toByteArray();
  }

  private static String format(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.format(Documents.text(xon), new XonWriter(out, Layout.INDENTED));
    return out.toString();
  }

  private static String copy(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.copy(Documents.text(xon), new XonWriter(out, Layout.INDENTED));
    return out.toString();
  }

  private int tags;
  private int guessed;
  private int byDefault;
  private int brokenFiles;
  private int brokenTags;
  private int brokenGuessed;
  private int brokenByDefault;

  /** Counts the tags whose attributes break across lines in the output as they did in the file. */
  private void measure(Path file) throws Exception {
    List<StyleGuess.Tag> before =
        StyleGuess.ofXml(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)).tags();
    List<StyleGuess.Tag> after = XonReader.guess(xon(source(file))).tags();
    StringWriter out = new StringWriter();
    Saxes.connect(Saxes.xmlReader(), new XonWriter(out, Layout.INDENTED)).parse(source(file));
    List<StyleGuess.Tag> plain = XonReader.guess(out.toString()).tags();
    if (before.size() != after.size() || before.size() != plain.size()) {
      return; // Entities or defaults changed the tags.
    }
    int same = 0;
    int samePlain = 0;
    for (int i = 0; i < before.size(); i++) {
      same += before.get(i).breaks() == after.get(i).breaks() ? 1 : 0;
      samePlain += before.get(i).breaks() == plain.get(i).breaks() ? 1 : 0;
    }
    tags += before.size();
    guessed += same;
    byDefault += samePlain;
    if (before.stream().anyMatch(t -> t.breaks() != StyleGuess.Breaks.ONE_LINE)) {
      brokenFiles++;
      brokenTags += before.size();
      brokenGuessed += same;
      brokenByDefault += samePlain;
    }
  }

  private static InputSource source(Path file) throws IOException {
    InputSource source = new InputSource(Files.newInputStream(file));
    source.setSystemId(file.toUri().toString());
    return source;
  }
}
