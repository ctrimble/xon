/** Where the site is, with a slash at the end. Shared links need whole addresses, and take them from here. */
export const ADDRESS = 'https://xiantrimble.com/xon/';

/** What the page says. Every XON text is made by the converter, so only XML is written here. */

const SATURN = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 80">
  <title>Saturn</title>
  <rect width="120" height="80" fill="#1d1b38"/>

  <g fill="#fff3b0">
    <circle cx="14" cy="15" r="1"/>
    <circle cx="33" cy="66" r=".7"/>
    <circle cx="89" cy="12" r=".8"/>
    <circle cx="108" cy="58" r="1"/>
  </g>

  <g transform="rotate(-16 60 40)" fill="none" stroke-width="5">
    <ellipse cx="60" cy="40" rx="42" ry="11" stroke="#b98a4a"/>
    <circle cx="60" cy="40" r="21" fill="#f0c878"/>
    <path d="M40 34q20 5 40 0" stroke="#dcae5c" stroke-width="3"/>
    <path d="M18 40a42 11 0 0 0 84 0" stroke="#e9c48a"/>
  </g>
</svg>
`;

/** The kinds of document, in the order of the tabs. The files are in examples/, or the text is here. */
export const EXAMPLES = [
  {
    id: 'web-page', file: 'web-page.html', tab: 'Web page', title: 'A web page',
    says: 'Mixed text is the hard case for a data format. Here the words stay in quotes and the elements sit between them, so you can see exactly which spaces count.',
  },
  {
    id: 'drawing', text: SATURN, tab: 'SVG drawing', title: 'An SVG drawing', draw: 'Drawn from the XON below',
    says: 'A drawing is nearly all attributes, so there are few end tags to lose. What goes is the punctuation around every shape.',
  },
  {
    id: 'formula', file: 'formula.mml', tab: 'Formula', title: 'A formula in MathML', draw: 'Drawn from the XON below',
    says: 'Kepler’s third law, one symbol to an element. In XML the tags are longer than the math. In XON you can find the math.',
  },
  {
    id: 'stylesheet', file: 'stylesheet.xsl', tab: 'Stylesheet', title: 'An XSLT stylesheet', result: 'stars.html',
    draw: 'What Java’s XSLT processor made of the XON',
    says: 'The test for 20 is written <code>&lt;</code> again and not <code>&amp;lt;</code>, because that character means nothing in XON. Java ran this file as it stands, over a star list that is written in XON too.',
  },
  {
    id: 'pom', file: 'pom.xml', tab: 'Maven POM', title: 'A Maven POM',
    says: 'Every value in a POM sits between two copies of its name. XON writes the name once. The comment and the blank lines stay where they were.',
  },
  {
    id: 'feed', file: 'feed.atom', tab: 'News feed', title: 'An Atom feed',
    says: 'The first summary carries HTML inside XML, which takes a row of escapes. In XON it reads as what it is.',
  },
  {
    id: 'schema', file: 'schema.xsd', tab: 'XML Schema', title: 'An XML Schema',
    says: 'Schemas nest deeply and repeat long names on the way out again. The brackets do that job with one character each.',
  },
  {
    id: 'doctype', file: 'handbook.xml', tab: 'DTD', title: 'A document with a DTD',
    says: 'Element rules, a photo that isn’t XML, a chapter that lives in another file. Few people miss writing these, but they are information, so XON has a place for each. It also spells out ATTLIST and NDATA, so this one comes out a little longer than the XML.',
  },
  {
    id: 'android', file: 'android-layout.xml', tab: 'Android screen', title: 'An Android layout',
    says: 'Attributes with a line each keep a line each. The converter works out the style of the file you give it, and follows it.',
  },
];

/** The rules, each with a line of XML. An inside is written in a root element, which is then left off. */
export const RULES = [
  { rule: 'An element is its name.', xml: '<br/>' },
  { rule: 'Attributes follow the name.', xml: '<img src="dome.jpg" alt="The dome"/>' },
  { rule: 'Children go in square brackets.', xml: '<ul><li/><li/></ul>' },
  { rule: 'Text goes in quotes, always.', xml: '<li>Bring a <em>red</em> torch</li>' },
  { rule: 'No brackets means it’s empty. The next thing is its neighbor.', xml: '<p><br/>Cocoa</p>' },
  { rule: 'Comments are written as in C. // is read too, and comes back as /* */.', inside: '<!-- why -->' },
];

export const RARITIES = [
  { rule: 'Instructions', inside: '<?print landscape?>' },
  { rule: 'References that stay references', inside: '&chapter2;', doctype: '<!DOCTYPE r [<!ENTITY chapter2 SYSTEM "chapter2.xml">]>' },
  { rule: 'The XML declaration', before: '<?xml version="1.0"?>' },
  { rule: 'Declarations in a DOCTYPE', declared: '<!NOTATION png SYSTEM "image/png">' },
];

/** The kinds of item in the W3C's XML Information Set. */
export const INFORMATION_ITEMS = [
  'Document', 'Element', 'Attribute', 'Processing instruction', 'Unexpanded entity reference', 'Character',
  'Comment', 'Document type declaration', 'Unparsed entity', 'Notation', 'Namespace',
];
