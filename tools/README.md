# Tools for XON

A linter, a language server, a VS Code extension and git diff support for
[XON](../java/README.md), version 0.5. They run on Node 20 or later, and need no Java and no packages.
`npm install` and then `npm run build` put each one in `dist/`, as a single file that is ready to use.

## VS Code

```
code --install-extension dist/xon-0.5.0.vsix
```

![Mistakes in a file, in the editor](editor-window.png)

Or in the Extensions view, open the `…` menu and pick **Install from VSIX**. It has colors, bracket
matching, folding, an outline, mistakes as you type, formatting on save, F2 to rename a namespace
prefix, and the element names that a file already uses. [editor/README.md](editor/README.md) has the
settings.

Formatting gives the bytes of `java -jar xon.jar format`. That lays the file out afresh. Of your own
spacing it keeps blank lines between nodes, as one each. `"xon.format.spacing": "keep"` leaves all of the
spacing between nodes as it is, as `copy` does.

## Lint

```
node dist/xon-lint.cjs file.xon folder
```

It prints `file:line:column: error: message`, and exits with 0 when nothing is wrong, 1 when something
is, and 2 when it can't read a file or a setting. Warnings alone give 0, unless you add `--strict`.

It reports every mistake in a file and not just the first. For what an earlier version wrote in another
way, like `?target "data"` or a comment as `# "why"`, it says what to write now, and the editor's quick
fix writes it, for one or for the whole file.
A valid file can also get these:

| Rule | Finds | |
|---|---|---|
| `unused-prefix` | A namespace prefix that no name uses and no value mentions | warning |
| `repeated-namespace` | A namespace declared again where it is already in force | warning |
| `text-beside-empty` | `br "Hello"` on one line, where the text looks as if it were in `br` | warning |
| `misleading-indent` | Indentation that tells another story than the brackets | warning |
| `xml-escape` | `&lt;` and the like, which are plain text in XON | warning |
| `missing-space` | `"Hello" b [ "world" ]`, which says "Helloworld" | info |
| `says-nothing` | `a [ ]` and `""` | info |

To change one, put a `.xonlint.json` in a folder. It counts for everything below it, in the editor as
well. `--off=RULE` does it for one run.

```json
{ "rules": { "missing-space": "off", "unused-prefix": "error" } }
```

There is no way to turn a rule off from inside a file. A comment in XON is part of the document.

## Git

These show XML files as XON in `git diff`, `git show` and `git log -p`. Put the path of your copy in the
first one.

```
git config --global diff.xml-as-xon.textconv 'node "/path/to/xon-textconv.cjs"'
git config --global diff.xml-as-xon.xfuncname '^[[:space:]]*([^][:space:]"/?!&[][^"]*("[^"]*"[^"]*)*\[)([[:space:]]*/[/*].*)?$'
git config --global diff.xon.xfuncname '^[[:space:]]*([^][:space:]"/?!&[][^"]*("[^"]*"[^"]*)*\[)([[:space:]]*/[/*].*)?$'
```

Then in a repository's `.gitattributes`, or in `~/.config/git/attributes` for all of them:

```
*.xml diff=xml-as-xon
*.xon diff=xon
```

The two long lines put the nearest element in the header of each change, for XML and for XON files.

- **It is only for looking at. A diff shown this way can't be applied as a patch.** For one that can,
  use `git diff --no-textconv`. `git format-patch` and `git add -p` always use the real lines.
- What only indents the XML is left out, but for blank lines, which show as one each. So a file that was
  only indented again shows no lines at all.
  Add `--exact` after the path to see that too.
- A file that isn't well-formed is shown as it is, under a line that says why. If only one side of the
  change is, all of it shows as changed.
- An XML file in UTF-16, which git takes for binary, gets a readable diff.
- `git config --global diff.xml-as-xon.cachetextconv true` makes a long `git log -p` faster. It stores
  the converted text in each repository, under `refs/notes`.

## Other editors

`node dist/xon-language-server.cjs --stdio` speaks the Language Server Protocol, 3.16 or later, for any
editor that does. Give it files that end in `.xon` as the language `xon`. The setting for spacing is
`{ "format": { "spacing": "keep" } }` in the initialization options. The grammar for the colors is a
TextMate one, `editor/syntaxes/xon.tmLanguage.json`.

## How it works

- `src/read.js` reads a file into a tree and stops at the first mistake, as the Java and JavaScript
  readers do. If there is one, `mend.js` reads the file again and carries on, and `repair.js` decides
  where a missing quote or bracket belongs. They follow [RECOVERY.md](../spec/RECOVERY.md), so an editor
  makes of a broken file what the Java reader's best effort mode does. `ahead.js` has what they share for
  looking ahead, past comments too, and `parse.js` puts them together.
- `src/lint.js` has the rules. The command and the server both call it.
- `src/server.js` answers an editor, with `features.js` and `rename.js`. `connection.js` carries the
  messages.
- Formatting, and the conversion for git, are `../js/xon.js`.

A rename changes every name that uses the prefix in the scope of its declaration. In `select="p:book"`
only the program that reads the value knows whether `p` is a prefix, so an editor that can will ask
about those one by one. One that can't leaves them alone and says how many there are.

## Tests and building

```
npm install
npm test
npm run build
```

`npm test` holds the reader against what the strict Java reader printed for 480 documents, and against
its repairs of 500 broken ones. It cuts files off everywhere, talks to the server as a process of its
own, colors the samples with VS Code's own engine, and runs `git diff` with the lines above. Where `git`
is wrapped so that it runs no programs, set `GIT` to the real one.

For more documents, have the Java project print them:

```
(cd ../java && mvn package)
CP="../java/target/classes:../java/target/test-classes:../java/target/lib/*"
mkdir -p /tmp/vectors && javac -cp "$CP" -d /tmp/vectors test/java/Vectors.java
java -cp "$CP:/tmp/vectors" com.xiantrimble.xon.Vectors random 0 2500 > /tmp/random.jsonl
node test/agree.js /tmp/random.jsonl
```
