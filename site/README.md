# The XON site

A page that explains [XON](../java/README.md), shows nine kinds of document in XML and XON, and
converts between the two. Once it is built, `site/` is the finished site: plain files, with relative
addresses only, so it works under any path. Nothing in it loads from another site.

```
cd src
node build.js     # writes site/index.html and site/xon.js
node test.js      # fails if an example isn't what the converter gives now
```

It needs Node 20 or later and no packages. The converter comes from [js](../js). **After any change to
it, build again.** The two files that the build writes in `site/` aren't in the repository. A workflow
builds and publishes them with each change on `develop`.

The pictures for shared links are drawn apart from that. After a change to `banner.html` or `icon.html`,
run `node build.js` and then `python3 banner.py`, which needs WeasyPrint and Poppler's `pdftoppm`.
`test.js` fails when a picture is out of date.

The site's address is `ADDRESS` in `src/content.js`. Shared links need whole addresses, so change it
there if the site moves, and build again.

| | |
|---|---|
| `src/page.html` | The page, headline included, with `{{names}}` for what the build fills in |
| `src/content.js` | The examples' descriptions, and the rules |
| `src/banner.html`, `src/icon.html` | The picture for shared links, and the icon beside it. The build fills in the first as `banner.filled.html` |
| `src/examples/` | The XML of the examples. Their XON is always made by the converter |
| `site/style.css`, `site/site.js` | Written by hand |
| `site/paint.js` | The colors, for the build and for the converter on the page |

`src/examples/stars.html` is what the JDK's XSLT processor gave for `stylesheet.xsl` and `stars.xml`,
both converted to XON first. Run it again if one of the three changes.

The numbers for repairs and file sizes on the page come from the Java project's README. They are
typed into `page.html`.

The typefaces are Inconsolata and Atkinson Hyperlegible Next, both under the SIL Open Font License.
Their licenses are beside them in `site/fonts/`.
