package com.smival.vk_music
import org.junit.Test
import org.junit.Assert.assertEquals
class TrackTextTest {
 @Test fun phoneExamples(){
    assertEquals("I’m Finished",trackText("I&#x2019;m Finished"))
    assertEquals("Je Ne T'Aime Plus",trackText("Je Ne T&#39;Aime Plus"))
    assertEquals("I'm Finished",trackText("I&#39;m Finished"))
    assertEquals("Éclipse",trackText("&#201;clipse"))
    assertEquals("Kasper Bjørke feat. Sísý Ey",trackText("Kasper Bj&#248;rke feat. S&#237;s&#253; Ey"))
    assertEquals("A & B",trackText("A &amp; B"))
    assertEquals("&#9999999; &#0; &unknown;",trackText("&#9999999; &#0; &unknown;"))
 }
}
