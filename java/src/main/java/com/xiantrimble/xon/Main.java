package com.xiantrimble.xon;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

/** The command line. */
public final class Main {

  private static final String TITLE = """
      XON: XML Object Notation
      More information per byte, but not terse.
      """;

  private static final String USAGE = TITLE + """

      usage:
        to-xon   [--tidy] [--min] [--attributes=WHERE] [in.xml [out.xon]]
        to-xml   [--tidy] [--attributes=WHERE] [--best-effort] [in.xon [out.xml]]
        copy     [--best-effort] [in.xon [out.xon]]
        format   [--min] [--attributes=WHERE] [--best-effort] [in.xon [out.xon]]
        compare  file.xml...
        help
        version

      With no file, or -, it reads standard input and writes standard output.

      to-xon --tidy     drop the line breaks and spaces that only indent the XML, but
                        keep its blank lines
      to-xml --tidy     indent the XML
      copy              parse and write again, keeping the spacing between nodes
      format            parse and write again, in the standard layout, keeping blank lines
                        between nodes
      compare           check that each file survives XML -> XON -> XML, and compare sizes

      --min             no spaces or line breaks that the format doesn't need
      --attributes=     WHERE a tag with two or more attributes puts them:
          guess         as the input mostly does (the default)
          one-line      beside the name
          own-lines     on a line each
          N             on a line each, if the tag is longer than N characters
      --best-effort     repair broken XON instead of stopping at the first mistake. Each
                        repair is listed on standard error, and the exit code is 3
      """;

  private Main() {}

  public static void main(String[] args) {
    try {
      System.exit(run(args));
    } catch (SAXParseException e) {
      print(e);
    } catch (NumberFormatException e) {
      System.err.print(USAGE);
      System.exit(2);
    } catch (SAXException | IOException e) {
      System.err.println(e.getMessage() == null ? e.toString() : e.getMessage());
    }
    System.exit(1);
  }

  private static void print(SAXParseException e) {
    System.err.println((e.getSystemId() == null ? "input" : e.getSystemId())
        + ":" + e.getLineNumber() + ":" + e.getColumnNumber() + ": " + e.getMessage());
  }

  /** Lists the repairs as they are made. */
  private static final class Repairs extends DefaultHandler2 {
    private int count;

    @Override
    public void error(SAXParseException repair) {
      count++;
      print(repair);
    }
  }

  private static int run(String[] args) throws IOException, SAXException {
    List<String> files = new ArrayList<>(List.of(args));
    boolean tidy = files.remove("--tidy");
    boolean min = files.remove("--min");
    Repairs repairs = files.remove("--best-effort") ? new Repairs() : null;
    Integer attributes = null;
    for (String option : List.copyOf(files)) {
      if (option.startsWith("--attributes=")) {
        files.remove(option);
        attributes = attributeWidth(option.substring(13));
      }
    }
    String command = files.isEmpty()
        ? "" : files.remove(0).replaceFirst("^--(help|version)$", "$1");
    if (files.stream().anyMatch(f -> f.startsWith("--"))) {
      command = "";
    }
    switch (command) {
      case "to-xon", "to-xml", "copy", "format" -> {
        // The whole result is built first, so an error never leaves half a file behind.
        InputSource in = input(files.isEmpty() ? "-" : files.get(0));
        byte[] result;
        if (command.equals("to-xml")) {
          result = xml(in, tidy, attributes, repairs);
        } else {
          StringWriter out = new StringWriter();
          XonWriter writer = writer(out, min, attributes);
          switch (command) {
            case "copy" -> Saxes.copy(in, writer, repairs);
            case "format" -> Saxes.format(in, writer, repairs);
            default -> {
              if (repairs != null) {
                throw new SAXException("--best-effort repairs XON, and to-xon reads XML");
              }
              Saxes.toXon(in, writer, tidy);
            }
          }
          result = utf8(out.toString());
        }
        if (files.size() < 2 || files.get(1).equals("-")) {
          System.out.write(result);
          System.out.flush();
        } else {
          Files.write(Path.of(files.get(1)), result);
        }
        return repairs == null || repairs.count == 0 ? 0 : 3;
      }
      case "compare" -> {
        return compare(files);
      }
      case "help" -> {
        System.out.print(USAGE);
        return 0;
      }
      case "version" -> {
        String version = Main.class.getPackage().getImplementationVersion();
        System.out.println(TITLE + "\nversion " + (version == null ? "unknown" : version));
        return 0;
      }
      default -> {
        System.err.print(USAGE);
        return 2;
      }
    }
  }

  private static InputSource input(String file) throws IOException {
    InputSource source = new InputSource(new ByteArrayInputStream(
        file.equals("-") ? System.in.readAllBytes() : Files.readAllBytes(Path.of(file))));
    if (!file.equals("-")) {
      source.setSystemId(file);
    }
    return source;
  }

  private static Integer attributeWidth(String option) {
    return switch (option) {
      case "guess" -> null;
      case "one-line" -> Style.ONE_LINE;
      case "own-lines" -> Style.OWN_LINES;
      default -> Integer.valueOf(option);
    };
  }

  private static XonWriter writer(StringWriter out, boolean min, Integer attributes) {
    XonWriter writer = new XonWriter(
        out, min ? XonWriter.Layout.MINIFIED : XonWriter.Layout.INDENTED);
    if (attributes != null) {
      writer.setAttributeWidth(attributes);
    }
    return writer;
  }

  /** Both sides hold the same information: indentation is dropped from both, or added to both. */
  private static int compare(List<String> files) throws IOException {
    System.out.printf("%-34s %-5s | %9s %9s %6s | %9s %9s %6s | %6s%n", "", "",
        "min XML", "min XON", "", "gzip XML", "gzip XON", "", "pretty");
    int failures = 0;
    for (String file : files) {
      String name = Path.of(file).getFileName().toString();
      try {
        byte[] back = xml(xon(input(file), true, false), false);
        boolean same =
            events(Saxes.xmlReader(), input(file)).equals(events(Saxes.xmlReader(), bytes(back)));
        failures += same ? 0 : 1;

        String xon = xon(input(file), true, true);
        String layout = xon(input(file), false, true);
        byte[] xml = xml(xon, false);
        int x = xml.length;
        int b = utf8(xon).length;
        int gx = gzip(xml);
        int gb = gzip(utf8(xon));
        System.out.printf("%-34s %-5s | %,9d %,9d %6s | %,9d %,9d %6s | %6s%n",
            name.length() > 34 ? name.substring(0, 34) : name, same ? "same" : "DIFF",
            x, b, change(x, b), gx, gb, change(gx, gb),
            change(xml(layout, true).length, utf8(layout).length));
      } catch (SAXException e) {
        failures++;
        System.out.printf("%-34s failed: %s%n", name, e.getMessage());
      }
    }
    return failures == 0 ? 0 : 1;
  }

  static List<String> events(XMLReader reader, InputSource source)
      throws IOException, SAXException {
    EventRecorder recorder = new EventRecorder();
    Saxes.connect(reader, recorder).parse(source);
    return recorder.events();
  }

  private static String xon(InputSource xml, boolean min, boolean tidy)
      throws IOException, SAXException {
    StringWriter out = new StringWriter();
    Saxes.toXon(xml, writer(out, min, null), tidy);
    return out.toString();
  }

  private static byte[] xml(
      InputSource xon, boolean tidy, Integer attributes, ErrorHandler repairs)
      throws IOException, SAXException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    XmlWriter writer = new XmlWriter(out);
    if (attributes != null) {
      writer.setAttributeWidth(attributes);
    }
    Saxes.toXml(xon, writer, tidy, repairs);
    return out.toByteArray();
  }

  private static byte[] xml(String xon, boolean tidy) throws IOException, SAXException {
    return xml(new InputSource(new StringReader(xon)), tidy, null, null);
  }

  private static InputSource bytes(byte[] document) {
    return new InputSource(new ByteArrayInputStream(document));
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static int gzip(byte[] data) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(out) {
      {
        def.setLevel(Deflater.BEST_COMPRESSION);
      }
    }) {
      gzip.write(data);
    }
    return out.size();
  }

  private static String change(int from, int to) {
    return String.format("%+.0f%%", 100.0 * (to - from) / from);
  }
}
