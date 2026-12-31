# XON: XML Object Notation

**More information per byte, but not terse.**

This is version 0.5 of the format. A file's name ends in `.xon`.

XON writes all the information in an XML document without repeating element names. An element is its
name, its attributes, and then its children in `[ ]`. All text goes in double quotes, and comments are
written as in C. The rest is as in XML.

## Principles

Each one is here for its effect on the people and tools that work with the files.

- **Nothing gets lost.** Whatever information an XML document has, an XON file has too, so converting is
  safe in both directions. *The rule:* every property of the XML Information Set has a syntax, and
  anything XML can't hold is an error.
- **Reformat freely.** Indent a file, wrap it or squeeze it onto one line, and it still says the same
  thing. *The rule:* the amount of whitespace never carries meaning. There is whitespace or there isn't,
  and only what is inside quotes, a comment or an instruction is data.
- **A diff shows what changed.** The real edit isn't buried under a reshuffle. *The rule:* attribute
  order is kept. A reader reports it and a writer never sorts.
- **Open and save without noise.** A tool that only opens and saves a file leaves it alone. *The rule:*
  a document settles after one loop. Read it and write it, and from then on every pass gives the same
  bytes.
- **Every file reads alike.** Whoever or whatever wrote it, a formatted file has one form for each thing.
  *The rule:* a writer has one way to write each thing. That is why there is no shorter form for tables,
  and why `//`, which readers take because people will try it, always comes out as `/* */`.
- **What you know still works.** Nobody learns a second way to write an instruction or a DOCTYPE, and
  either can be pasted from one format into the other. *The rule:* XON has its own form only where that
  saves the reader something, for elements, text and comments. Everything else is written as in XML,
  where another form would save nothing.

## Side by side

| | XML | XON |
|---|---|---|
| Element with children | `<a><b/><c/></a>` | `a [ b c ]` |
| Attributes, namespaces | `<p:a x="1" xmlns:p="urn:p"/>` | `p:a x="1" xmlns:p="urn:p"` |
| Text | `<title>Dune</title>` | `title [ "Dune" ]` |
| Mixed content | `<p>Hello <b>world</b>!</p>` | `p [ "Hello " b [ "world" ] "!" ]` |
| Text after an empty element | `<p><br/>Hello</p>` | `p [ br "Hello" ]` |
| Comment | `<!-- why -->` | `/* why */` |
| Processing instruction | `<?target data?>` | `<?target data?>` |
| Entity left unexpanded | `&chapter2;` | `&chapter2;` |
| Escapes | `a &lt; "b" \` | `"a < \"b\" \\"` |
| XML declaration | `<?xml version="1.0" encoding="UTF-8"?>` | `<?xml version="1.0" encoding="UTF-8"?>` |
| DOCTYPE | `<!DOCTYPE book SYSTEM "book.dtd">` | `<!DOCTYPE book SYSTEM "book.dtd">` |

## Where an element ends

Attributes end at the first thing that isn't `name=`. What comes there decides:

- **A `[`:** it opens the element's children, and the element ends at the matching `]`.
- **Anything else:** the element is empty and has already ended. What follows is its sibling.

So `li id="x" br "Hello" em [ "Dune" ]` is four siblings: `li`, `br`, the text and `em`. A reader
needs to look past one name, to see whether an `=` follows it.

## Comments

```
/* The reading list. Say "hi" to Dune. */
ul [
  li [ "Dune" ]   // by Frank Herbert
]
```

**`/* text */`** is a comment, and its text is everything in between, exactly: `/* why */` is
`<!-- why -->`, with both spaces. It can hold line breaks and quotes as they are. Only `*/` would end
it early, so there is one escape: in a `*`, any number of backslashes and a `/`, the text has one
backslash less than the file.

| In the text | In the file |
|---|---|
| `*/` | `*\/` |
| `*\/` | `*\\/` |
| `*\\/` | `*\\\/` |
| `\n`, `\`, `/*`, `//`, `"` | The same. Nothing else is an escape |

**`// text`** runs to the end of the line or of the file, and is only for reading. It means the same as
`/* text */`: whatever whitespace is around the text, it gets one space on each side, and with no text
it is `/**/`. Each `//` is a comment of its own, and nothing in it is an escape. A writer never writes
one, so `// by Frank Herbert` comes out as `/* by Frank Herbert */`.

**Where they go.** Between nodes. An element's start, from its name to its `[`, can't hold one, because
XML has no place for it there. So `li /* why */ id="x"` and `li // why` with the `[` on the next line
are errors. The comment goes in front of the element, or inside its brackets.

**What they can't hold** is what XML's can't: `--`, a `-` at the end, or a control character. A divider
like `// -----` is therefore an error. `// =====` is fine.

**In a DOCTYPE,** where everything is as in XML, a comment is too: `<!-- why -->`. Each form is an error
in the other's place.

## Instructions

```
<?xml version="1.0"?>
<?xml-stylesheet type="text/xsl" href="book.xsl"?>
book [
  title [ <?php echo $title; ?> ]
]
```

**`<?target data?>`** is written exactly as in XML. The data is everything after the whitespace that
follows the target, up to the first `?>`, even if it looks like attributes. Like a comment, it holds
quotes, brackets and line breaks as they are. It has no escapes and needs none, because `?>` can't be in
there in XML either. With no data it is `<?target?>`.

**`<?xml version="1.0"?>`** is the exception. XML's own grammar gives it attributes, so here they are
attributes as in an element, in double quotes. It isn't an instruction, and can only be the first thing
in the file.

**Where they go.** Between nodes, or between the declarations of a DOCTYPE. Their ends keep them apart
from what is around them, so they need no whitespace.

## The DOCTYPE

```
<!DOCTYPE book SYSTEM "book.dtd" [
  <!ELEMENT book (title,para+)>
  <!ENTITY chapter2 SYSTEM "chapter2.xml">
]>
book id="b1" [
  title [ "Dune" ]
  &chapter2;
]
```

**`<!DOCTYPE … [ … ]>`** is written exactly as in XML, with everything in it.

**`&chapter2;`** is a reference to an entity, and goes between nodes. A character goes in a string, so
`&lt;` and `&#169;` between nodes are errors. In a string, `&` means nothing: `"&lt;"` is four characters.

## Grammar

`NCName` and `Char` are XML's. Whitespace may go between any two tokens below, except inside a
`QName` or a reference, inside a comment or an instruction, where it is text, and right after `<?`.

```
document    = [ properties ] { misc } [ doctype { misc } ] element { misc }
properties  = "<?xml" attributes "?>"                    version, encoding, standalone

element     = QName attributes [ "[" { child } "]" ]
attributes  = { QName "=" string }
child       = element | string | misc | reference

misc        = comment | instruction
comment     = "/*" { Char } "*/"                         up to the first "*/"
            | "//" { Char except line breaks }
instruction = "<?" NCName [ whitespace { Char } ] "?>"   up to the first "?>"
reference   = "&" NCName ";"

doctype     = XML's "doctypedecl", with names that are QNames or NCNames where namespaces ask for it

QName       = NCName [ ":" NCName ]
string      = '"' { Char except '"' and '\' | escape } '"'
escape      = "\" ( '"' | "\" | "/" | "n" | "r" | "t" | "b" | "f" | "u" four hex digits )
```

Whitespace has to go in two places:

- **Between two names,** or they would be one: `a b`.
- **Between a value and a name or a string,** where a value is any string that isn't text: an
  attribute's. So `x="1" y="2"` and `x="1" "text"`, but `"text"em` is fine, and so
  are `/* why */em` and `<?page-break?>em`.

Beyond the grammar:

- `a`, `a [ ]` and `a [ "" ]` all mean an empty element. A writer writes `a`.
- An instruction's target can't be `xml` in any mix of capitals, as in XML.
- Strings side by side as children join, so `"a" "b"` is `"ab"`.
- A string, a comment or an instruction may hold line breaks as they are. A raw CRLF or CR counts as
  one `\n`, as in XML.
- Namespaces work as in XML: an undeclared prefix is an error, and so is a repeated attribute.
- Anything XML can't hold is an error, so every valid file converts to XML. Control characters, and
  so `\b` and `\f`, need `version="1.1"`.
- Curly braces and `#` mean nothing outside quotes, comments and instructions, and are an error there.
  So is a `<` or a `?` that isn't the start or the end of an instruction or of the DOCTYPE.

### XML's spaces are text

`<a/><b/>` is `a b`, and `<a/> <b/>` is `a " " b`. The space between the names in the first is only
there to keep them apart, and never turns into a space in XML.

### What the encoding means

An XON file is UTF-8. `encoding` in `<?xml ?>` is a property of the *document*: the encoding its XML
form is written in. Converting to XML uses it, and turns characters that it lacks into references. So
an ISO-8859-1 file goes to XON and back to the same bytes.

A file that starts with `<?xml` can be taken for XML by a program that looks at the content and not at
the name. If it then trusts an `encoding` other than UTF-8, it shows the wrong characters, and may save
them. Emacs looks for that declaration in every file. VS Code never does. `file` on a command line calls
such a file XML.

Without `<?xml ?>` the XML form is UTF-8 with no declaration. `encoding="UTF-16"` can stand without
a version, for the UTF-16 files that have no declaration.

## How a writer lays it out

None of this changes what a file means. A writer that is given the spacing between nodes keeps it.
Otherwise:

- Each child starts a line, unless its element starts with text. Then the children stay on one line.
- In an element whose attributes have a line each, every child starts a line.
- Text after an empty element or a comment starts a line of its own. Beside `select="@pages"` it would
  look like another value. After an instruction it stays on the line, as in
  `p [ "Hello " <?php echo $name; ?> "!" ]`.
- A comment is always `/* */`, with its text as it is, line breaks included. So is an instruction, with
  one space between its target and its data.
- Whitespace with a line break in it, which is how XML is indented, goes at the end of the line it
  ends.
- `[` stays on the line of the last attribute.
- In a DOCTYPE, each declaration starts a line. `<!ATTLIST>`s for one element with nothing in between
  become one. With two attributes or more, each has a line of its own.

## The Information Set, property by property

"Follows" means that the property can be worked out from others, as it is for an XML file.

| Item | Property | How it is written |
|---|---|---|
| Document | children, document element | The nodes at the top level |
| | version | `<?xml version="1.0"?>`. No `<?xml ?>`, no value |
| | character encoding scheme | `encoding="…"`, or UTF-8 |
| | standalone | `standalone="yes"` or `"no"`, or left out |
| | notations, unparsed entities | `<!NOTATION>` and `<!ENTITY>` in the DOCTYPE |
| | base URI | Follows from where the file is |
| | all declarations processed | Follows: false if there is an external DTD that wasn't read |
| Element | namespace name, local name, prefix | `prefix:name`, with the namespace declared in scope |
| | attributes | In order, after the name |
| | children | In order, inside the `[ ]` |
| | namespace attributes | `xmlns="…"` and `xmlns:p="…"`, in their place among the attributes |
| | in-scope namespaces, base URI, parent | Follow |
| Attribute | namespace name, local name, prefix | As for elements |
| | normalized value | The string. It means exactly what it says |
| | specified | Written means specified. Left out, with a default declared, means not |
| | attribute type | In `<!ATTLIST>` |
| | references, owner element | Follow |
| Processing instruction | target, content | `<?target content?>` |
| | notation, base URI, parent | Follow |
| Unexpanded entity reference | name | `&name;` |
| | system and public identifier | `<!ENTITY name PUBLIC "…" "…">` |
| | declaration base URI, parent | Follow |
| Character | character code | The character, or an escape |
| | element content whitespace | Follows from `<!ELEMENT>` |
| | parent | Follows |
| Comment | content | `/*content*/` |
| Document type declaration | system and public identifier | `<!DOCTYPE name PUBLIC "…" "…">` |
| | children | `<?target content?>` among the declarations |
| Unparsed entity | name, identifiers, notation name | `<!ENTITY name SYSTEM "…" NDATA …>` |
| Notation | name, identifiers | `<!NOTATION name SYSTEM "…">` |
| | declaration base URI, an entity's notation | Follow |
| Namespace | prefix, namespace name | The `xmlns` attributes in scope |

**Kept, though the Information Set leaves it out.** Attribute order, the DOCTYPE name, element
content models, default values, declaration order, references to parameter entities and comments inside
a DOCTYPE.

**Not kept, and not in the Information Set.** CDATA section boundaries (the text stays), `<a/>`
against `<a></a>`, quote style, character references against plain characters, whitespace inside
tags, and entity boundaries once an entity has been expanded.

**Never read.** An external DTD stays where it is and only its identifiers are kept.

## Earlier versions

- **0.4** wrote an instruction as `?target "data"`, the XML declaration as `!document version="1.0"`, a
  DOCTYPE as `!doctype book system="book.dtd" [ !element book "(title,para+)" ]`, and a reference as
  `&chapter2`.
- **0.3** wrote a comment as `# " why "`.
- **0.2** put everything but text in braces: `{ ul { li id="x" { br } "Hello" } }`. It isn't in
  this repository.
- **0.1** had both: `{ ul [ { li } ] }`.
