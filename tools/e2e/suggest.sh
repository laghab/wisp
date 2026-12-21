#!/usr/bin/env bash
# On-device checks for suggestions and auto-correct (task 3.3). Usage: tools/e2e/suggest.sh <adb-serial>
DEV="${1:?adb serial}"; source "$(dirname "$0")/lib.sh"; FAILED=0
clear_field() { a input keyevent KEYCODE_MOVE_END; for _ in $(seq 1 14); do a input keyevent KEYCODE_DEL; done; sleep 0.4; }

launch_field

type_word teh; tap $SPACE
expect "auto-correct: teh + space -> the" "the "

tap $BKSP
expect "one backspace takes the correction back" "teh"
tap $SPACE; sleep 0.4
expect "and it is not corrected again" "teh "

clear_field
type_word world; adb -s "$DEV" exec-out screencap -p > "${SHOTS:-/tmp}/suggest_bar.png"
tap $SLOT_M; sleep 0.4
expect "tapping the middle suggestion applies it" "world "

clear_field
type_word hello; tap $SPACE; sleep 0.4
expect "a correct word is left alone" "hello "

# Missing and misplaced apostrophes, and the pronoun I.
clear_field
type_word thats; tap $SPACE; sleep 0.4
expect "missing apostrophe: thats + space -> that's" "that's "
tap $BKSP
expect "one backspace takes the contraction fix back" "thats"

clear_field
type_word dont; tap $SPACE; sleep 0.4
expect "dont + space -> don't" "don't "

clear_field
type_word cant; tap $SPACE; sleep 0.4
expect "cant + space -> can't (even though cant is a rare word)" "can't "

clear_field
type_word im; tap $SPACE; sleep 0.4
expect "im + space -> I'm" "I'm "

clear_field
type_word were; tap $SPACE; sleep 0.4
expect "a real word is not turned into a contraction: were stays were" "were "

clear_field
type_word a; tap $SPACE; type_word i; tap $SPACE; sleep 0.4
expect "the pronoun I is capitalised mid-sentence" "a I "
exit $FAILED
