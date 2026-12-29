# XON: XML Object Notation

**More information per byte, but not terse.**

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
processing instructions, and a DOCTYPE with its declarations. Attribute order is kept. A file that goes
from XON to XML and back, or the other way round, stops changing after the first pass.

This is version 0.3, an experiment, and the format can still change.

## What is here

| Folder | What it holds |
|---|---|
| [spec](spec) | The format itself: its [grammar](spec/GRAMMAR.md), how a [broken file is repaired](spec/RECOVERY.md), and [shortcuts that were left out](spec/SHORTCUTS.md) |
| [java](java) | A SAX reader and writer, and a command line. Needs Java 21 and Maven |
| [js](js) | The same in one JavaScript module without dependencies, and a page that converts as you type |
| [tools](tools) | A linter, a language server, a VS Code extension, and XML shown as XON in `git diff` |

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
No license is granted yet. All rights reserved.

The packages that the parts use have licenses of their own. The VS Code extension has some of them
built in, and carries their notices in `THIRD-PARTY-NOTICES.txt`.
