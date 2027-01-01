package com.looksee.browser;

/** How much of the page a screenshot covers, and how a desktop browser captures it. */
public enum PageScreenshot {
  /** The visible viewport. */
  VIEWPORT,
  /** The full page, scrolled and stitched by Shutterbug. */
  FULL_PAGE_SHUTTERBUG,
  /** The full page, stitched by AShot. */
  FULL_PAGE_ASHOT,
  /** The full page, stitched by Shutterbug with a pause between scrolls. */
  FULL_PAGE_SHUTTERBUG_PAUSED
}
