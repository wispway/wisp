"""Offline layout regression check. Run with Python Playwright and installed Chrome."""
from pathlib import Path

from playwright.sync_api import sync_playwright


url = (Path(__file__).resolve().parents[1] / 'site/index.html').as_uri()
with sync_playwright() as playwright:
    browser = playwright.chromium.launch(channel='chrome')
    page = browser.new_page(locale='en-US', reduced_motion='reduce')
    page.route('https://**/*', lambda route: route.abort())
    page.goto(url)
    page.wait_for_selector('html[data-motion="on"] .hero-title.is-visible')
    page.focus('#langMenuBtn')
    page.keyboard.press('Enter')
    page.keyboard.press('Tab')
    assert page.locator('.lang-opt:focus').get_attribute('data-lang') == 'system'
    page.keyboard.press('Escape')
    assert page.locator('#langMenuBtn:focus').get_attribute('aria-expanded') == 'false'

    # Disable transitions for deterministic geometry at both sides of the breakpoints.
    page.goto(url + '?motion=off')
    for lang in ('en', 'zh'):
        page.click('#langMenuBtn')
        page.click(f'.lang-opt[data-lang="{lang}"]')
        page.click('#langMenuBtn')
        for width in (320, 360, 380, 381, 420, 421, 600, 901, 1081, 1200, 1201, 1366, 1440, 1920):
            page.set_viewport_size({'width': width, 'height': 900})
            checks = page.evaluate('''() => {
                const rect = selector => document.querySelector(selector).getBoundingClientRect();
                const title = document.createRange();
                title.selectNodeContents(document.querySelector('.hero-title span'));
                const text = title.getBoundingClientRect();
                const display = rect('.laptop-unit');
                const rail = rect('#langDropdown');
                return {
                    header: rect('#themeToggle').right <= innerWidth && rail.left >= rect('.brand-link').right,
                    inline: rail.right <= rect('#langMenuBtn').left && rail.bottom >= rect('#langMenuBtn').top,
                    headline: text.bottom <= display.top || text.right <= display.left,
                    notch: rect('.os-menu-left').right <= rect('.laptop-notch').left &&
                           rect('.os-menu-right').left >= rect('.laptop-notch').right,
                    devices: display.right <= innerWidth && rect('.android-frame').right <= innerWidth,
                };
            }''')
            assert all(checks.values()), (lang, width, checks)
        page.click('#langMenuBtn')
    page.evaluate('window.scrollTo(0, 600)')
    assert page.locator('.topbar').bounding_box()['y'] < 0
    browser.close()
