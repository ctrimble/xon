# XON: XML Object Notation

**More information per byte, but not terse.**

XON is a JSON-like way to write the information in an XML document, here with a Java reader and
writer. [GRAMMAR.md](../spec/GRAMMAR.md) describes version 0.5 of the format.

```
xsl:for-each select="book" [
  xsl:sort select="@pages" data-type="number"
  li id="{@id}" class="book {@status}" [
    em [ xsl:value-of select="title" ]
    xsl:text [ " by " ]
    xsl:value-of select="author"
  ]
]
```

An element is its name, its attributes, and then its children in `[ ]`. An empty one has no brackets,
and text is always in quotes. That comes from a whole stylesheet,
[reading-list.xsl.xon](samples/reading-list.xsl.xon), which Java's own XSLT processor runs as it is.

Comments are written as in C, with `/* */`. A reader takes `//` too. Instructions, the DOCTYPE and
references to entities are written as in XML.

## Principles

- **Nothing gets lost.** An XON file has all the information of the XML, so converting is safe both ways.
- **Reformat freely.** Indent a file or squeeze it onto one line, and it still says the same thing.
- **A diff shows what changed.** Attributes keep their order, so the edit isn't buried under a reshuffle.
- **Open and save without noise.** After the first pass, every trip there and back gives the same bytes.
- **Every file reads alike.** A formatted file has one form for each thing, whoever wrote it.
- **What you know still works.** Instructions, a DOCTYPE and entities are as in XML, and can be pasted.

[GRAMMAR.md](../spec/GRAMMAR.md#principles) has the exact rule behind each.

[SHORTCUTS.md](../spec/SHORTCUTS.md) sketches three ideas that aren't in it.

## Try it

It needs Java 21 and Maven.

```
mvn package
java -jar target/xon.jar to-xon --tidy pom.xml pom.xon
java -jar target/xon.jar to-xml --tidy pom.xon
java -jar target/xon.jar copy pom.xon
java -jar target/xon.jar format --attributes=own-lines pom.xon
java -jar target/xon.jar compare pom.xml samples/everything.xml
java -jar target/xon.jar help
```

`to-xon` keeps every character by default. The line breaks that indent an XML file are text as far
as XML can tell, so they show up as `"\n  "` strings. `--tidy` drops them, which is a guess: in
`<p><b>one</b>⏎<i>two</i></p>` it would drop a line break that matters. It leaves alone any element
with other text in it, and anything under `xml:space="preserve"`. Where it drops a blank line, the XON
gets one.

## In code

`XonReader` is a standard `XMLReader`, so it goes wherever a SAX parser goes:

```java
transformer.transform(new SAXSource(new XonReader(), input), result);
```

`XonWriter` is a `ContentHandler`, and also a `LexicalHandler`, `DeclHandler` and `DTDHandler`.
`Saxes.connect(reader, writer)` registers it as all four, and `Saxes` has each conversion ready made.

Reading XML uses Apache Xerces, because the JDK's own copy doesn't report processing instructions
inside a DOCTYPE. Both lose any character beyond U+FFFF, such as an emoji, from an entity's text.
`XercesConfiguration` corrects that for Apache Xerces, by way of two private fields, so it is tied to
version 2.12.2. A parser of your own choice, passed to `Saxes.xmlReader`, is used as it is. The XON
reader and writer need only the JDK.

## Broken files

Reading stops at the first mistake, unless you ask for best effort:

```
java -jar target/xon.jar copy --best-effort broken.xon fixed.xon
```

```java
reader.setFeature(XonReader.BEST_EFFORT, true);
```

Then the reader repairs what is wrong and carries on. What comes out is always a complete, balanced
document, so XSLT or a DOM can use it. Each repair goes to `ErrorHandler.error` with its line and
column. The command line prints the repairs, and its exit code is 3 when there were any. A valid file
gives the same events either way, and a 28 MB one took about 15% longer.

An event can't be taken back once it is sent. So while a file's indentation disagrees with its
brackets, the reader holds events back until it can tell which of them is right:

```
ul [
  li [
    em [ "Dune"
    " by "
  ]
  li [ "Next" ]
]
```

Here the `]` of `em` is missing. The brackets alone would put the second `li` inside the first, and
only complain at the end of the file. The indentation puts it back where it was meant to be. In a file
whose brackets add up, indentation has no say. [RECOVERY.md](../spec/RECOVERY.md) has all the rules.

To see how good the guesses are, one character was taken out of one of 6,800 real files, about 900 times
for each kind, and the repaired document compared with the original:

| Taken out | The original comes back |
|---|---:|
| A `]` | 895 of 897 |
| A `[` | 890 of 897 |
| A quote | 812 of 900 |

The rest are repaired too, but into something else. A quote missing in front of a few words, for
example, makes elements of them, and in a DOCTYPE it loses the declaration. These are files laid out by this writer. Without any indentation, a
missing `]` goes to the end of the file.

## Loops

Parse a file to SAX events, write those events, and the same file comes back.

| Route | First pass | After that |
|---|---|---|
| XON → SAX → XON | Every byte the standard SAX events can carry, spacing between nodes included | The same bytes |
| XON → XML → XON | All the information, in the writer's own layout | The same bytes |
| XML → XON → XML | All the information | The same bytes |
| Either, through a JDK DOM | Loses the DOCTYPE, the XML declaration, unexpanded entities and attribute order (sorted by name, `xmlns` first) | The same bytes |

What SAX has no event for settles on the first pass: spacing between a name, its attributes and the
`[`, an empty pair of brackets, which escape was used, an empty string, CRLF inside a string or a
comment, a `//` comment, which becomes `/* */`, and a byte order mark.

### Spacing between nodes

The reader reports it through `ContentHandler.ignorableWhitespace`, with an empty call where two
nodes touch, and the writer puts back exactly that. Where there was no call, because the source was
XML or a filter added an element, the writer copies the spacing of the node before. So a change in
the middle of a file laid out by hand touches only its own lines.

- **It is off in a plain `XonReader`.** The JDK's Transformer writes ignorable whitespace into
  XML as text, so `p [ "Hello " b [ "world" ] ]` would gain spaces. A DOM built by the Transformer
  drops it. Turn it on with the feature `XonReader.LAYOUT`. `Saxes.xonReader()` does.
- **After an empty element it belongs to the parent.** The reader has to look past it to know that the
  element is empty, but reports the end of the element first, and where it really ended.
- **The writer to XML drops it.** In XML it would be text, and come back as a quoted string.
- **From XML, whitespace is always text,** even where a DTD makes it ignorable.

### Attributes on their own lines

A tag with two or more attributes puts them on one line, or on a line each once the tag is longer
than some width. The width is a setting on both writers: 100, always, never, or any number.

The command line guesses it from the input, in either format: the width that reproduces the line
breaks of the most tags, whether the first attribute stays beside the name, and the indentation. No
evidence means 100, and an indentation of two spaces. On 5,665 XML files it reproduced the breaks in 99.8% of 119,386 tags, against 62%
with the default alone. In the 354 files that break any tags, it was 99.2% against 63%.

The indentation is what most children that start a line add to that of their parent, counting only the
nodes, other than text, whose parent starts a line too. If there are none, an XON file has three more
places that count: text that starts a line, a node that starts a line where its parent doesn't, and a
declaration, or any other node, that starts a line inside a DOCTYPE. The indentation of a parent is
that of the line its name is on. `\r\n` ends a line, and so does a `\r` or `\n` on its own, so
indentation is only ever spaces and tabs. The writer uses all of these places, so the next guess finds
the same indentation in what it wrote.

The first tag is written before the last is read, so guessing holds the whole input in memory. In
code it is off until `Saxes.guessStyle(reader, writer)`, and the guess is the reader property
`Style.PROPERTY`.

### Blank lines

`copy` keeps every line as it was. `format` lays the file out afresh, and of the old spacing it keeps
only blank lines between nodes, because people use them to group things. The exact rule:

- **What counts.** There is a blank line between two nodes when the whitespace between them has two
  line breaks or more. `\r\n` is one line break, and so is a `\r` or `\n` on its own.
- **What comes out.** One blank line, however many there were: the line break and indentation the node
  gets anyway, with a `\n` in front. A node that would have stayed on the line, such as an element after
  text, gets the line break and indentation of its parent's children.
- **What comes after.** The next nodes are laid out as if there had been no blank line, so they copy the
  new indentation without it, as they copy any other.
- **Where they go.** After a `[`, before a `]`, before the first node of the file and after the last.
- **Nodes** are elements, text, comments, processing instructions, references and declarations, inside
  a DOCTYPE and at the top of the file too. Strings side by side are one text and come out as one, so
  a blank line between them goes. Formatting drops an empty string, `""`, and a blank line on either
  side of it counts for the nodes around it.
- `--min` drops them all.

`to-xon --tidy` keeps them in the same way, from the indentation it drops. `to-xml --tidy` does so in
the other direction, wherever it adds indentation: an empty line in front of the node, with no spaces
in it. Outside the root and inside a DOCTYPE there are none to keep from XML, since XML parsers don't
report the spacing there, and `to-xml` adds none.

## A limit that comes from the XML parser

An entity that is declared only in an external DTD and used inside an *attribute* disappears, and
neither Apache Xerces nor the JDK says so. In text, the reference is kept, and so is a `%name;` among the
declarations.

## Tests

`mvn test` takes each property of the Information Set and a set of awkward documents through both
XML parsers, and loops 1,000 random documents along each route, some laid out as badly as the grammar
allows. It also breaks small documents at every place, cuts the samples off after every character, and
checks that whatever comes out of a repair is valid. `-Ddocuments=10000` runs more of them. `-Dcorpus=/some/folder` takes every XML file in a
folder of yours through the loop.

## Size

Both sides hold the same information, with indentation dropped. "Laid out" compares both indented,
in the style of the original file. "0.2" is the version that had braces around every element. A
DOCTYPE is the same in both.

| File | XML | XON | | 0.2 | gzip | | Laid out |
|---|---:|---:|---:|---:|---:|---:|---:|
| Keyboard layouts (nested elements) | 40,922 | 27,023 | −34% | −34% | 4,688 → 4,403 | −6% | −18% |
| Maven parent POM | 60,347 | 46,878 | −22% | −22% | 13,880 → 12,500 | −10% | −14% |
| XSLT stylesheet | 240,357 | 200,593 | −17% | −15% | 29,001 → 27,297 | −6% | −10% |
| MIME types | 2,245,826 | 1,914,751 | −15% | −13% | 337,891 → 330,103 | −2% | −9% |
| Word styles | 349,459 | 303,439 | −13% | −11% | 11,145 → 10,692 | −4% | −11% |
| Locale data (mostly attributes) | 363,214 | 349,303 | −4% | −2% | 59,308 → 58,980 | −1% | +18% |
| Language codes (attributes only) | 894,917 | 878,821 | −2% | −1% | 107,895 → 107,772 | 0% | −2% |
| SVG logo | 883,795 | 876,341 | −1% | 0% | 285,324 → 284,971 | 0% | −1% |

What it saves is end tags, and the `</>` around an empty element. Gzip already removes most of what
they cost. A file made of attributes has few end tags. The locale data grows when laid out because its elements mix comments
with stray spaces, and each run of those becomes a quoted string.

## Others with the same aim

- **[SML](https://lists.gnome.org/archives/xml/2018-April/msg00005.html)** (Jean-François Larvoire) is
  the closest: `book id="1" {author "X";title "Y"}`, both directions, with a patched libxml2. Its
  [project page](https://github.com/JFLarvoire/libxml2) says declarations and processing instructions
  work only in simple cases.
- **[XMQ](https://github.com/libxmq/xmq)** converts XML, HTML and JSON both ways, with its own tools
  in C.
- **[XML in KDL](https://github.com/kdl-org/kdl/blob/main/XML-IN-KDL.md)** uses KDL's syntax, and keeps
  a DOCTYPE as one string.
- **[SXML](https://en.wikipedia.org/wiki/SXML)** uses Scheme's lists.
- **[FtanML](https://blog.saxonica.com/mike/2012/08/ftanml---a-new-markup-language.html)** (Michael Kay)
  is a new language and doesn't try to carry all of XML: no comments, processing instructions or
  namespaces.
- **[MinML](https://bford.info/2022/12/28/minml/)** respells tags as `em[text]`.
- **[PXSL](https://hackage.haskell.org/package/pxsl-tools)** describes only a one-way trip, to XML.
- **[x8l](https://github.com/XenoAmess/x8l)** is in Java and reports about 16% smaller than XML.

What this one adds is the combination: every property of the Information Set in one syntax, DTD
declarations as ordinary nodes, kept attribute order and layout, and a plain SAX reader and writer.
