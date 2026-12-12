package bayern.kickner.kodic.dev

import com.microsoft.playwright.Browser
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import java.nio.file.Files
import java.nio.file.Path

/**
 * Renders `static/icon.svg` to the PNG icons browsers and phones ask for (`./gradlew renderIcons`). Run it again
 * after changing the icon, the PNGs are versioned.
 */
fun main() {
    val static = Path.of("src/main/resources/static")
    val svg = Files.readString(static.resolve("icon.svg"))
    Playwright.create().use { playwright ->
        val browser = playwright.chromium().launch()
        mapOf("apple-touch-icon.png" to 180, "icon-192.png" to 192, "icon-512.png" to 512).forEach { (name, size) ->
            val page = browser.newPage(Browser.NewPageOptions().setViewportSize(size, size))
            page.setContent("<html><body style=\"margin:0;background:#04060F\">${svg.replace("<svg ", "<svg width=\"$size\" height=\"$size\" ")}</body></html>")
            page.screenshot(Page.ScreenshotOptions().setPath(static.resolve(name)))
            println("Wrote ${static.resolve(name)}")
        }
    }
}
