package com.xiantrimble.xon;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import javax.xml.XMLConstants;

/** The prefixes in scope at each open element. */
final class NamespaceScopes {

  private final Deque<Map<String, String>> scopes = new ArrayDeque<>();

  NamespaceScopes() {
    scopes.push(Map.of(
        "", "",
        XMLConstants.XML_NS_PREFIX, XMLConstants.XML_NS_URI));
  }

  void push(Map<String, String> declared) {
    if (declared.isEmpty()) {
      scopes.push(scopes.element());
    } else {
      Map<String, String> next = new HashMap<>(scopes.element());
      next.putAll(declared);
      scopes.push(next);
    }
  }

  void pop() {
    scopes.pop();
  }

  /** The namespace bound to the prefix, or null when there is none. */
  String uri(String prefix) {
    return scopes.element().get(prefix);
  }

  /** A non-empty prefix bound to the namespace, or null when there is none. */
  String prefix(String uri) {
    for (Map.Entry<String, String> e : scopes.element().entrySet()) {
      if (!e.getKey().isEmpty() && e.getValue().equals(uri)) {
        return e.getKey();
      }
    }
    return null;
  }

  /** The prefix that an xmlns attribute declares ("" for the default), or null for any other. */
  static String declaredPrefix(String attributeName) {
    if (attributeName.equals("xmlns")) {
      return "";
    }
    return attributeName.startsWith("xmlns:") ? attributeName.substring(6) : null;
  }

  static String declaration(String prefix) {
    return prefix.isEmpty() ? "xmlns" : "xmlns:" + prefix;
  }
}
