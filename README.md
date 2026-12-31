# XON: XML Object Notation

**More information per byte, but not terse.**

[See it side by side with XML, and convert your own](https://xiantrimble.com/xon/)

XON is a text format for everything an XML document can say, written more like JSON. An element is its
name, its attributes, and then its children in `[ ]`. Text is always in quotes, and no name is written
twice.

```xml
<list name="Winter reading">
  <book id="dune" status="read" pages="412">
    <title>Dune</title>
    <note>Read the <em>appendices</em> too.</note>
  </book>
</list>
```

```
list name="Winter reading" [
  book id="dune" status="read" pages="412" [
    title [ "Dune" ]
    note [ "Read the " em [ "appendices" ] " too." ]
  ]
]
```

It covers the whole [XML Information Set](https://www.w3.org/TR/xml-infoset/): namespaces, comments,
processing instructions, and a DOCTYPE with its declarations.

Comments are written as in C, with `/* */`, and a reader takes `//` too. Instructions, `<?target data?>`,
a whole `<!DOCTYPE … [ … ]>` and references to entities, `&chapter2;`, stay exactly as XML writes them.

This is version 0.5, an experiment, and the format can still change.

## Principles

- **Nothing gets lost.** An XON file has all the information of the XML, so converting is safe both ways.
- **Reformat freely.** Indent a file or squeeze it onto one line, and it still says the same thing.
- **A diff shows what changed.** Attributes keep their order, so the edit isn't buried under a reshuffle.
- **Open and save without noise.** After the first pass, every trip there and back gives the same bytes.
- **Every file reads alike.** A formatted file has one form for each thing, whoever wrote it.
- **What you know still works.** Instructions, a DOCTYPE and entities are as in XML, and can be pasted.

The [grammar](spec/GRAMMAR.md#principles) has the exact rule behind each.

## What is here

| Folder | What it holds |
|---|---|
| [spec](spec) | The format itself: its [grammar](spec/GRAMMAR.md), how a [broken file is repaired](spec/RECOVERY.md), and [shortcuts that were left out](spec/SHORTCUTS.md) |
| [java](java) | A SAX reader and writer, and a command line. Needs Java 21 and Maven |
| [js](js) | The same in one JavaScript module without dependencies, and a page that converts as you type |
| [tools](tools) | A linter, a language server, a VS Code extension, and XML shown as XON in `git diff` |
| [site](site) | The [XON site](https://xiantrimble.com/xon/), which goes out again with each change on `develop` |

Each has a README of its own.

## Try it

```
cd java
mvn package
java -jar target/xon.jar to-xon --tidy pom.xml
```

With only Node, 20 or later:

```
node js/cli.js to-xon --tidy java/pom.xml
```

## Tests

Every push builds and tests all three parts. It also runs `./compare.sh`, which has the Java version
print what it makes of random documents, most of them with mistakes put in. The JavaScript version and
the tools have to give the same bytes, and the same mistakes in the same places.

## License

Copyright 2026 Christian Trimble.
Licensed under the [Apache License, Version 2.0](LICENSE).

The packages that the parts use have licenses of their own, and so do the site's two typefaces. The
VS Code extension has some of the packages built in, and carries their notices in
`THIRD-PARTY-NOTICES.txt`.
