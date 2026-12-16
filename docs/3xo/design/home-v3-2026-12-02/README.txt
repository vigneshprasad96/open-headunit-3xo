Open Headunit 3XO - home, round 3 (2026-12-02): painted sunset, minimal.

renders/compare-all.png   all three layouts, dusk and day side by side
renders/<A|B|C>-<dusk|day>.png   each one at 2x of the head unit's 1280x480

A Horizon   the painting fills the screen; clock top left, CarPlay + now playing + 3 icons along the bottom.
B Postcard  the painting lives inside the CarPlay tile; clock, now playing and Radio/Apps/Settings on the right.
C Shoreline quiet sky with the controls in one row on top; the painting is a strip along the bottom.

Per screen: clock, one CarPlay button with its state, now playing, radio/apps/settings. Gone from today's card:
greeting, "Apple CarPlay" title, "@vp ready", "Wireless - tap to connect", chips, Android Auto button, menu.

Lightweight in the app: the scene is drawn once into one bitmap (or VectorDrawable) per time of day; panels are
flat translucent fills, no blur, no animation. Day/dusk would switch with the car's lights or the clock.

source/home.html?v=A|B|C&t=dusk|day is the mockup; render with ../tools/shoot (WebKit, Swift):
  ../tools/shoot "$PWD/source/home.html?v=A&t=dusk" out.png 1280 480 1
