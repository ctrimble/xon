<!-- Turns the star list into a page. -->
<xsl:stylesheet
    version="1.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform">

  <xsl:output method="xml" omit-xml-declaration="yes"/>

  <xsl:template match="/stars">
    <ul>
      <xsl:for-each select="star">
        <xsl:sort select="@magnitude" data-type="number"/>
        <li id="{@id}">
          <strong>
            <xsl:value-of select="name"/>
          </strong>
          <xsl:choose>
            <xsl:when test="@split &lt; 20"> is a close pair. </xsl:when>
            <xsl:when test="@split"> is an easy pair. </xsl:when>
            <xsl:otherwise> is on its own. </xsl:otherwise>
          </xsl:choose>
          <xsl:apply-templates select="note"/>
        </li>
      </xsl:for-each>
    </ul>
  </xsl:template>

  <xsl:template match="em">
    <em>
      <xsl:apply-templates/>
    </em>
  </xsl:template>
</xsl:stylesheet>
