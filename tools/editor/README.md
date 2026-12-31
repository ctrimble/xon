# XON for VS Code

**More information per byte, but not terse.**

For `.xon` files, which hold what an XML document says in a lighter syntax:

- **Colors, matching brackets and folding.** Ctrl+/ or Cmd+/ puts the selected lines in a comment, any
  comments in them included, and takes them out again. `//` works too, and formatting writes it as `/* */`.
- **A quick fix** for what earlier versions wrote in another way, such as `?target "data"` for
  `<?target data?>`, or `# "why"` for `/*why*/`.
- **Mistakes as you type,** all of them and not just the first, and warnings for what is legal but
  probably not meant. A `.xonlint.json` file turns rules off, here and on the command line alike.
- **Formatting,** also when you save. A file with a mistake in it stays as it is.
- **An outline** of the elements.
- **Rename** (F2) on a namespace prefix. Where the prefix might also be used inside a value, as in
  `select="p:book"`, the editor shows you those places first.
- **Element names** that the file already uses, as you type one.

## Settings

- `xon.format.spacing`: `standard` lays a file out afresh. A blank line between nodes stays, several
  become one, and there are none just inside a bracket. `keep` leaves all your line breaks and spaces
  between nodes as they are.
- To format only when you ask: `"[xon]": { "editor.formatOnSave": false }`.

The checking runs on VS Code's own Node. It needs neither Java nor a network.

## License

Copyright 2026 Christian Trimble. Under the Apache License, Version 2.0. The packages built into this
extension keep their own licenses, which are in `THIRD-PARTY-NOTICES.txt`.
