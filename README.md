# Release graphics · TailSocks and BirdSocks

The media branch holds the bilingual graphics used in GitHub releases. The shared source lives in [TailSocks media](https://github.com/bropines/tailsocks/tree/media/template). Each version also keeps the exact template used to render it.

## One task per image

* Put the product mark and name at the top left and the version at the top right. Use mint for TailSocks and amber for BirdSocks.
* Use a short title and one line explaining what the reader can do. Close with one tip or a limitation. At 700 px wide both languages should have the same baseline and no clipped or orphaned text.
* For an interface change, put two or three numbered actions on the left and the real Compose component on the right. Use preview data without credentials or personal information. For a tall screen, show the relevant part below the graphic at 370 px wide.
* For behavior that changes over time, keep the same ReleaseFrame and replace the center row with up to three states. Label the trigger, time and outcome. The [exit node diagram](https://raw.githubusercontent.com/bropines/tailsocks/media/releases/6.10.0/profiles-en.png) is an example of a sequence.
* Use the 700 × 425 dp canvas at 320 dpi. Export 1400 × 850 PNGs. Keep English and Russian in the same source. Include the same instructions in the release text for accessibility.
* Write the English summary, image and caveats first. Follow with a Russian details section in the same order, then the changelog. Give each image a descriptive alt text. Link to a versioned path on the media branch and verify both URLs.

## Reproduce the proxy graphic

Check out the application tag with its Android build dependencies ready. In a separate worktree of the media branch, open releases/VERSION/source. From the Android checkout run `bash /absolute/path/to/source/render.sh tailsocks` or `bash /absolute/path/to/source/render.sh birdsocks`. Use a clean checkout. The renderer creates a temporary screenshot test. In BirdSocks it also makes the private card visible to the test for the duration of the render. Check the working tree after rendering.

The renderer reads version.properties, uses the Android screenshot test harness and writes two PNGs beside the script. Review both at half size. For the next release, copy the template and replace the example content and the preview name together. Keep the versioned images of existing releases intact.
