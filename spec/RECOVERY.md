# How a broken XON file is repaired

A valid document's meaning never depends on how much whitespace there is. A repair is something else:
it guesses at what someone meant, and there, indentation is a hint worth taking.

A reader in best effort mode never gives up. It repairs what is wrong, says what it did and where,
and always gives a complete, balanced document. This page has the rules, so that two readers can
repair a file the same way. Strict reading, where the first mistake is the end, stays the default.

**A valid file is never touched.** Every rule needs a definite mistake, something that
[GRAMMAR.md](GRAMMAR.md) or XML doesn't allow. A file that only looks odd is read as it is written.

**Nothing is lost quietly.** Every repair is reported with a line and a column. Where text can't stay
what it was meant to be, it is kept as something else before it is dropped.

**A repaired document is valid.** Written out, it needs no repair the next time.

## 1. Strings

A quote that is missing turns the rest of the file inside out, so this comes first. A string is
*doubtful* if it holds a line break, if something other than whitespace, `[` or `]` touches its
closing quote, or if it never closes. The `?>` of `<?xml ?>` may touch one.

**Does the string stand?** Until the first repair, the file may still be valid. So for a doubtful
string, read on from its closing quote, looking only at which token follows which. If nothing is wrong
up to the end of the file, or for 65,536 characters, the string stands.

**Where should it end?** Otherwise, or once anything has been repaired, compare these places to end it:

1. **Where it does now,** if it closes at all.
2. **At the end of its first line,** if it holds a line break or never closes. Leave out a comment there,
   if it comes after whitespace or a bracket, ends on that line and has nothing after it. Then leave out
   whitespace, a `[`, and any `]` that has no `[` in the string. Then leave out a `?>` that no `<?` on the
   line goes with, as in `<?xml version="1.0?>`.
3. **In front of any brackets at its end:** `id="dune [ ` becomes `dune`.
4. **In front of `name =` or `name [` at its end,** and any `]` before that: `id="dune pages=` becomes
   `dune`, and `"Dune ] author [ ` becomes `Dune`.
5. **The same, with one more name:** `"Hello em x=` becomes `Hello`.
6. **Nowhere:** the opening quote itself is dropped.

For each, read on until something is wrong or another string is doubtful. The place that gets furthest
wins, and the first of them if several do. How far it got is the start of the token that is wrong, or
the end of the doubtful string. A string that never closes is wrong at its opening quote.

If no quote follows at all, and what is left has no `[`, `]` or `=` in it, the file was cut off inside
the string, and the string runs to the end.

"Which token follows which" is: a `[` only after a name or an attribute, an `=` only after a name that
can be an attribute, a string after `=`, whitespace between a value and a name or a string, no comment or
instruction that never closes, and no character that starts nothing. A comment or an instruction counts
as one token, whatever is in it, and after it comes no `[` and no attribute. A `?>` is fine where an
attribute could be, as the end of `<?xml`. When comparing places, a value without quotes is fine, and so
are a `#`, a `?target`, a `!doctype` and a `&name` without its `;`, with what they are read as in sections 2
and 3. A DOCTYPE counts as one token too, up to its end by rule 3.
Escapes, namespaces and the balance of brackets don't count.

## 2. Small mistakes

Each of these is settled where it stands.

| Mistake | Repair |
|---|---|
| Unknown or unfinished escape, `\q` or `\u00` | The backslash is text, and what follows it is read as usual |
| Character that XML can't hold, half a surrogate pair, bytes that aren't valid | U+FFFD |
| Control character that should be escaped, in version 1.1 | Kept |
| `x='1'` | `x="1"`, if it closes on the same line |
| `x=1 2"`, a value with only a closing quote | `x="1 2"`, if the quote is on the same line, is followed by whitespace, `[`, `]` or the end, and isn't after brackets, `name =` or `name [` |
| `x=1` | `x="1"`, up to whitespace, a quote, a bracket or `=`. A quote right after it is dropped |
| `x=` and then anything else | `x=""` |
| No whitespace after a value | Read as if it were there |
| Repeated attribute, also through two prefixes | The first stays |
| `a [ x="1" …`, attributes just inside the bracket | They belong to `a` |
| `x="1"` anywhere else out of place, as after `]` or text | An element: `x [ "1" ]` |
| Undeclared prefix `p` | Declared on that element, as `xmlns:p="urn:undeclared:p"`. An `xmlns:p=""` there is replaced |
| Element with the prefix `xmlns` | Its name without the prefix |
| Declaration that XML forbids, as `xmlns:p=""` in version 1.0 | Dropped |
| `p:` with no name after it | `p` |
| `# "text"`, as comments were before version 0.4 | `/*text*/` |
| Any other `#` | The rest of the line is a comment, as after `//` |
| Comment inside an element's start or `<?xml ?>` | It goes in front, in its order. See below |
| `/*` that never closes | If a `[`, `]` or `=` comes after it, the rest of its line is the comment, less any brackets at its end as in place 2 for strings. Otherwise the file was cut off inside it, and the rest of the file is. Either way its text gets one space on each side, as after `//` |
| `--` in a comment, or `-` at its end | `- -`, and a space at the end |
| `?target "data"`, as instructions were before version 0.5 | `<?target data?>`. Without a string, `<?target?>` |
| `?target data?>`, where only the `<` is missing | `<?target data?>`, if the `?>` is on the same line with no `<?` in front of it |
| `?>` in the string of a `?target`, whitespace at its start | `? >`, and the whitespace dropped |
| `<?target` that never closes | As for `/*`: the rest of the line or the rest of the file, less the whitespace at its end |
| `<?target/data?>`, no whitespace after the target | Read as if it were there |
| `<?` with no name after it | Dropped, up to its `?>` if it has one |
| Target `XML`, or `xml` in another mix of capitals | Dropped |
| `<!-- text -->` outside the DOCTYPE | `/*text*/`. If it never closes, as for `/*` |
| `&name`, as references were before version 0.5 | `&name;` |
| `&amp;`, `&lt;`, `&gt;`, `&quot;`, `&apos;` or `&#…;` between nodes | The character, as text |
| Any other `&name;` that isn't declared, or that stands for text | The text `&name;`. If its declaration was dropped, that isn't reported again |
| `{` after a name or an attribute | `[` |
| `}` | `]` |
| Any other `{`, and any other character that starts nothing, such as `,` | Dropped. Characters like that side by side are one mistake |
| In front of one of the element's attributes: a `=` after a value, a `?`, `!` or `&` with a space after it, or a `]` with nothing open | Dropped, and the attribute belongs to the same element |

### Comments inside a start

XML has no place for a comment between an element's name and its `[`. A reader can tell that it is in one
as soon as it gets to a comment there: it looks past that comment, and any more right behind it, and if
a `[`, a `{` or an attribute follows, the element's start isn't over. So nothing has to be held back:
the element hasn't been sent yet, and the comments go out first.

- `li /* why */ id="x"` becomes `/* why */ li id="x"`, and so does `li id=/* why */"x"`.
- `p // why` with a `[` on the next line becomes `/* why */ p [`.
- `a [ /* why */ x="1" b ]` becomes `/* why */ a x="1" [ b ]`, since the attribute belongs to `a`.
- `a /* why */ b` is valid. The comment is between two elements.
- In `<?xml ?>` it goes after, since nothing can be in front.

A comment also counts as inside where a value has to come, after an attribute's `=`, whatever comes
instead. After an old `?target` it does only if a string follows. Any other comment stays where it is.

## 3. The prolog

| Mistake | Repair |
|---|---|
| `<?xml ?>` that isn't first | Dropped, whole |
| `!document` or `?xml`, as before version 0.5 | Read as `<?xml`. It needs no `?>` |
| `<?xml` without its `?>` | Added after the last attribute |
| Anything else between the attributes of `<?xml` and a `?>` on the same line | Dropped |
| Property of `<?xml ?>` that isn't allowed | Dropped. `version="1.0"` is added if the others need one |
| Unknown `!word` | Dropped, with the names, attributes and strings after it on its line, and a block if one follows |

### The DOCTYPE

A mistake in a declaration drops that declaration and no more. So the first thing to know is where it
ends: at the first `>` outside quotes, or in front of a `<`, of a `]` with a `>` behind it, or of the end
of the line where the file ends, if one of those comes first. A quote that has its partner only on a later
line, right in front of more text, doesn't count as one.

| Mistake | Repair |
|---|---|
| Second `<!DOCTYPE`, or one after the root's start | Dropped, with all it holds. It declares nothing |
| No name after `<!DOCTYPE` | Dropped, with all it holds |
| Anything else wrong between the name and the `[` or `>` | The rest of the line up to there is dropped, identifiers included |
| Declaration where the `[` or `>` should be | A `[` is added |
| `>` with no declaration, comment, `%name;` or `]` after it | A `]` is added |
| Declaration that is wrong in any way | Dropped. In an `<!ATTLIST`, the attributes in front of the mistake stay |
| Declaration without its `>`, right otherwise | Added |
| `/* text */`, `// text` or a `#` between the declarations | `<!--text-->`, with the text it would have elsewhere |
| `%name` or `&%name` | `%name;` |
| `%name;` whose text has a mistake in it | The reference is dropped |
| `&name;` among the declarations | Dropped |
| Text or a stray character among the declarations | Dropped |
| Name among the declarations, or the end of the file | The DOCTYPE ended before it |
| No `>` after the `]` | Added |

Before version 0.5, a DOCTYPE was written `!doctype name public="…" system="…" [ … ]`, with
`!element name "model"`, `!attribute element name type="…" use="…" default="…"`,
`!entity name "text"` or `!entity name public="…" system="…" notation="…"`, and
`!notation name public="…" system="…"` in it. All of that is read as what it was. A whole old DOCTYPE is
one mistake, and so is each old declaration in a new one. In one that is wrong itself, the names,
attributes and strings that are left on its line are dropped with it. Identifiers that XML can't hold on
a `!doctype` are dropped.

## 4. Brackets

| Mistake | Repair |
|---|---|
| Something other than a `]`, comments and instructions follows the root | The root hadn't ended: its `]` is dropped, and all that follows is inside it |
| Text or a reference before the root | It goes inside the root, at the start |
| `]` with nothing open | Dropped |
| `[` that follows no name | It and its `]` are dropped. What is in it stays. In front of the root, only the `[` is |
| Elements still open at the end | A `]` for each is added |
| No element at all | One named `document` is added |

These alone put a missing `]` at the end of the file, and drop a `]` too many at the root. That is
always balanced, but often the wrong place. Rule 5 finds a better one.

## 5. Indentation, as a hint

Indentation never means anything in a valid file, and it can't cause a repair. It only helps to choose
*where* a repair goes, once the brackets are known not to add up. It isn't used if every line so far
that starts with a node or a `]` has the same indentation.

Every open element remembers the indentation of the line that it starts on. Widths are compared, with
a tab going to the next multiple of 8. These spots are doubtful:

- **A.** A node that starts a line and isn't indented further than the element it is in, unless that is
  the root.
- **B.** A `]` that starts a line and isn't indented like the element it closes.
- **C.** A `]` that doesn't start a line and closes an element that opened on an earlier one. It stops
  being doubtful if the next node that starts a line is indented no further than that element, or if a
  `]` that starts a line fits before that. If such a `]` is indented further than what it closes, C
  stays doubtful for good.
- **D.** An empty element that starts a line. It stops being doubtful if the next node that starts a
  line is indented no further than it, or if a `]` that starts a line fits first.

From the first doubtful spot on, the reader holds back what it reads. It stops doubting, and sends all
of it as written, when no spot is doubtful any more, or when a `]` starts a line and closes, at the same
indentation, an element that was open before the doubt began.

If the brackets turn out not to add up while it is holding back, it goes through what it holds again.

**The file ends with elements open.** In front of a node at A, each element that is indented as far or
further is closed. In front of a `]` at B, each element indented further is closed, if one indented
like the `]` is open around them. That goes on until as many `]` have been added as were missing, and
any left over go at the end. The root is never closed this way.

**Something follows the root, a `]` included.** The odd one is the first `]` that is indented further
than the element it closes, or the first at C that is still doubtful, whichever comes first. Before
dropping it, look for the empty element that it was meant to close, among those in the same parent:

- For a `]` that starts a line, the last one before it that starts a line with the same indentation, if
  no line after it is indented as little.
- For any other `]`, the one that starts the same line.

If there is one, and there is something between it and the `]`, it gets a `[` and the `]` stays.
Otherwise the `]` is dropped. If there is no odd one, the root's is.

At most 100,000 nodes are held back. After that they are sent as written, and the hint is only used
to say which line looks wrong.

## How repairs are reported

In Java, each goes to `ErrorHandler.error`, with the position of the mistake. A handler that throws
stops the reading. `fatalError` is only for strict reading.

The position is the start of what is wrong. For something that is missing, it is the start of what lacks
it, and the message says where it was added:

- a missing `[` or `]`: the element's name, once for each element
- a missing closing quote: the opening one
- a value without quotes, or none: the attribute's name
- missing whitespace: what it is missing in front of
- a comment in the wrong place, or a comment or an instruction that never closes: where it opens
- a missing `?>` of `<?xml`, or `>` of the DOCTYPE: where it was added
- anything wrong in a declaration: where the declaration opens. The message says what it was

## Examples

[broken.jsonl](../java/samples/broken.jsonl) has about 440 broken documents, one to a line, with the
document that the Java reader makes of each and the places it reports. The test class `Recovery` writes
such files, with thousands of cases, for comparing another reader with this one.
