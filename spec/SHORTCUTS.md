# Shortcuts that aren't in XON

Three sketches, measured but not built, and left out. The percentages compare minified files with and
without the shortcut, and then the same after gzip. They were measured on version 0.2.
Nothing that has changed since, such as the comments of 0.4, makes a difference to them.

## 1. Tables

For many siblings with the same name and the same attributes, say the names once.

```
languages [                                 languages [
  language code="aaa" name="Ghotuo"           *language code name [
  language code="aab" name="Alumu-Tesu"         "aaa" "Ghotuo"
  language code="aac" name="Ari"                "aab" "Alumu-Tesu"
]                                               "aac" "Ari"
                                              ]
                                            ]
```

- **Gains:** 39% on the language codes (7% after gzip), 6% on the locale data, and nothing on most
  others. It is the only one of the three that helps files made of attributes, where dropping end
  tags does nothing.
- **Ambiguity:** none, since no name starts with `*`. The strings divide into rows by counting, so
  one forgotten value shifts every value after it, and only the total can give it away.
- **Diffs:** changing a value is one line. Giving one row an extra attribute splits the table.
- **Also:** a writer has to look ahead at the siblings, so it can't stream.

## 2. The parent's prefix

A name that starts with a colon takes the prefix of the element around it, and an attribute that
starts with one takes its own element's.

```
w:p [ w:pPr [ w:pStyle w:val="Body" ] w:r [ w:t [ "Hello" ] ] ]
w:p [ :pPr [ :pStyle :val="Body" ] :r [ :t [ "Hello" ] ] ]
```

- **Gains:** 7% on the Word document (1% after gzip). Nothing where there are no prefixes.
- **Ambiguity:** none, since no name in XML with namespaces starts with a colon.
- **Diffs:** an element's lines now depend on what is around it. Moving one, or searching for
  `w:t`, stops working on text alone.

## 3. Chains

An element whose only child is another element runs on with `>`.

```
build [ plugins [ plugin [ artifactId [ "maven-jar-plugin" ] ] ] ]
build > plugins > plugin > artifactId [ "maven-jar-plugin" ]
```

- **Gains:** 2% on the Word document and at most 1% elsewhere. It saves lines and closing brackets
  more than bytes.
- **Ambiguity:** none, since `>` can't be in a name.
- **Diffs:** the worst of the three. Adding a second plugin turns one line back into four.

## Decision

None of the three is in XON.

Tables were considered and left out, because they would cost more than the bytes are worth:

- They add a second way to write the same thing.
- A value no longer says what it is.
- A writer can't stream, since it has to look ahead at the siblings.

The parent's prefix and chains save little, and each makes a line mean less on its own. The plain
format stays simpler to read and to diff.
