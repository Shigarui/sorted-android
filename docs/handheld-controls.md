# Sorted on an Android handheld

In Files, move with the D-pad. Use **A** to open an item, **B** to go back, **X** to mark files, and **Y** for actions. For a group rename choose **Bulk rename**. On supported local images choose **Disc tools**. Use the in-app manual for the current mapping.

The interactive preview below is a design prototype. Some routes and controls are proposals. The preview never accesses real files.

## Try it

Open [the offline preview](controller-demo.html) in a browser. Use the on-screen buttons, keyboard or a [standard-mapped browser gamepad](https://www.w3.org/TR/gamepad/#remapping). Refresh resets the sample folders and controller layout. The preview supports navigation, marking, copying and button tests. Other commands show their labels only. The sample shows one pane at a time.

1. Press **Y** on a file. Scroll to the bottom. Watch “More below” change to “More above”. Press **B** to return to the same row.
2. Press **X**, move down and press **X** again. **Y** now shows a short menu. When it fits, there are no arrows. Try **More actions ›** for the full list, then **B**. A chevron opens a group. An up or down arrow means more rows in this list. Tap an arrow or use the right stick to page.
3. Choose **Copy to other pane** with **A**. Cancel has focus. Press **Down → A** to confirm, then **R** to check the copies. **L** returns to your previous position.
4. **Select** (keyboard **S**) opens Quick access. **A** opens the guide. **B** backs out one level at a time.

### Check a physical pad

Press and release a button to connect. From Files open **Select → Controller setup → Test buttons**. If Select is unavailable, use **Left → Controller setup**. Try each direction, shoulder, face button and vertical stick movement separately, returning to neutral between inputs. The tester shows the detected position or direction, its mapping and the default Files action without executing it. Exit with **Select**, two separate presses of **B** or the on-screen Finish button.

Choose **Swap A/B** or **Swap X/Y**. The labels update to show where A and X now sit. Keyboard and touch still use the named actions. Recheck in the tester before trying the sample copy. A browser that reports a nonstandard pad needs keyboard or touch for this demo. Check the actual Android events separately.

### Routes to try from Files

Use Up/Down to highlight each label and A to enter it. B restores the previous highlight and scroll position. In the preview, tabs open as nested menus so their proposed commands can be inspected safely.

| Goal | Shortcut | Check |
| --- | --- | --- |
| Work on several items | X on each → Y → More actions | Copy stays first in the short menu. Moving the cursor off a marked row keeps the same targets. |
| Change folder defaults | Right → Sort & options | Sorting and hidden files stay separate from creating files and running rules. |
| Preview rules | Select → Main tabs → Rules → Dry Run | Keep Run All separate and require review before execution. |
| Check a failed job | Select → Main tabs → Activity → Retry one | Offer retry on the individual failure before Retry all. |
| Find cloud retention | Select → Main tabs → Settings → Android/data backup → Auto-delete | The long Settings list scrolls. The three choices at the end fit in three rows. B returns to Android/data backup. |

For the Android pilot, put the guide and button tester in the drawer as well as Quick access. Keep **Left → Main tabs** available when Select is reserved. L/R should stay bound to the panes in Files, so moving through tabs never changes the destination by accident.

## Proposed defaults

| Input | Files | Elsewhere |
| --- | --- | --- |
| D-pad or left stick ↑ ↓ | Move one row. Hold to repeat. Stop at either end. | Move through the current list, menu or form. Scroll long text even if it has no buttons. |
| D-pad or left stick ← → | Left opens Places. Right opens Folder tools. | Traverse a horizontal group, enter a submenu or adjust a focused control. Back always has its own button. |
| L / R (L1 / R1) | Focus pane 1 / 2 directly, including stacked and paged views. Repeating the current shoulder does nothing. | Outside Files, move to the previous / next main tab in Files, Rules, Activity, Settings order. No tab changes inside a dialog. |
| A or D-pad center | Use the row's normal action. With marks, toggle the row as touch does. | Activate the focused control once. |
| B | Dismiss the top layer, leave search, clear marks, go up one archive or folder level, in that order. At a storage root show the Places hint and stay put. | Close a layer or return to Files. Leave Android system Back available. |
| X | Toggle a mark without opening the item. The last unmark exits selection. | Toggle a checkable row, e.g. an app in backup selection. Otherwise unused. |
| Y | Open the existing long-press actions for one item or the selection actions for all marks, even if the cursor is on an unmarked row. | Offer actions for the focused rule, connection or activity entry where available. |
| Select / View | Quick access to the guide, search, sort, switch pane and active transfer. | Guide and main destinations. |
| Right stick ↑ ↓ | Page by the visible rows with one row of overlap. | Page within the top scrollable surface. Never move the list behind a dialog. |

Show the current labels in a slim strip, e.g. **A Open · B Up · X Mark · Y Actions · Select Help**. Change labels with the mode and show the marked count on the correct pane. In short landscape windows, put the hints in the title area and keep the full guide under Select. Show hand-held hints automatically, hide them on touch, and allow Always / Auto / Off. Offer swap A/B and X/Y with a button tester for different printed layouts. Keep the guide reachable through Settings and the Manual if the OS intercepts Select. No required chords or long holds.

## Reachability

| Starting point | Route and behavior |
| --- | --- |
| Places | Use the existing drawer for phone, removable media, NAS, connections, bookmarks, Storage overview, the four tabs, Trash and Manual. Add a jump to Tools & Navigation for long bookmark lists. |
| Folder tools | Group the existing header, sort and + actions. Include Up, breadcrumbs, storage, refresh, split view, search, sort/hidden, select all, re-index, start folder, new folder/file, bookmark, paste, clear clipboard, new rule, folder toggle, Run here and local Game tools. Offer Jump by letter using the same sections as the touch scroller. |
| Item or selection | Single item uses the existing action dialog, including quick rule, cut/copy, move, share, rename, archive operations and properties. For a batch expose select all/none, cut, copy/move to other pane, ZIP and delete. State the destination and count before changes. Keep storage restrictions and hide unsupported archive writes. |
| Search, Rules and editors | A enters a field. Hand editing to the keyboard. B closes the keyboard first. Use left/right on scope, filter and action chips. Make rule priority, Dry Run, Run now, edit, delete and folder toggles reachable. Return to the edited rule. |
| Activity and transfers | Make retry, undo, filters and details reachable. Select → Transfer shows progress and an explicit cancel action. B leaves progress visible in the background without cancelling work. |
| Settings and utilities | Group by section. Support connections, Deep Access, backup selection/schedule/restore, storage, Trash, game previews, Manual and diagnostics. Provide numeric/hex input for touch color controls. System pickers, permissions, keyboards, account sign-in and external viewers may require touch. Restore focus on return. |

**Safety.** No single shortcut deletes, installs, overwrites, runs live rules or cancels work. Focus Cancel on a review dialog. Show full target path, storage and conflict policy before a transfer. Revalidate the source, destination and marks before enqueueing. If a drive vanished or a refresh changed the selection, cancel the pending action and explain why. Never activate a replacement row on key release. Preserve ordinary touch and accessibility actions.

## Showing what is off screen

Keep a high-contrast outline on the focused row, a check on marked rows and a separate active pane label. A row can have all three states. Reveal the entire focused control above the bottom bar and floating button. Never reserve an extra row just to display a hint.

| More content before / after | Cue at the edge of the current list |
| --- | --- |
| No / no | No arrows or scrollbar. Also suppress them before layout and for empty, loading and error states. |
| No / yes | ↓ More below |
| Yes / yes | ↑ More above and ↓ More below |
| Yes / no | ↑ More above |

Use measured overflow, including partially clipped controls. The same three options might fit in portrait and scroll in landscape. Use left/right equivalents on chip rows and breadcrumbs. Show position such as **4 / 17** for known lists, with disabled headings excluded from menu counts. Announce position and available directions through semantics without making hints focusable. Recompute after filtering, rotation, folding, font changes and keyboard appearance. Scope each cue to its own pane, menu, dialog or inner list.

## Implementation notes

Use the [Android controller event table](https://developer.android.com/games/sdk/game-controller/controller-input) when building the input mapper. The [browser standard layout](https://www.w3.org/TR/gamepad/#remapping) below is for comparing the preview on the same device. Record the physical button and observed event separately on each handheld.

| Control | Android input to check | Browser test input |
| --- | --- | --- |
| A, B, X, Y | `KEYCODE_BUTTON_A`, `KEYCODE_BUTTON_B`, `KEYCODE_BUTTON_X`, `KEYCODE_BUTTON_Y` | Buttons 0–3, south, east, west, north |
| L, R, Select | `KEYCODE_BUTTON_L1`, `KEYCODE_BUTTON_R1`, `KEYCODE_BUTTON_SELECT` | Buttons 4, 5, 8 |
| D-pad | `KEYCODE_DPAD_*` or `AXIS_HAT_X`, `AXIS_HAT_Y` | Buttons 12–15, up, down, left, right |
| Left stick, right stick vertical | `AXIS_X`, `AXIS_Y`, `AXIS_RZ` | Axes 0, 1, 3 |

Two existing callbacks need a review step before controller activation. In [FilesScreen.kt](../app/src/main/java/com/shigarui/sorted/ui/FilesScreen.kt), tapping an installable package can start installation, and `transferToOtherPane` clears the marks and enqueues with `ConflictPolicy.RENAME`. Route A on a package to details first. For copy or move, review the other pane and the rename policy before calling the transfer callback. B must leave the selection intact. In [RulesScreen.kt](../app/src/main/java/com/shigarui/sorted/ui/RulesScreen.kt), keep focus on Close when Dry Run offers Execute Now.

- **Baseline.** On the running 0.9.16 emulator, two injected D-pad Down events moved focus between Settings controls. R1 and Select left focus on the same control. This is a limited focus check. There is no explicit gamepad or joystick routing in the current Android sources.
- **Input.** Follow [Android controller input](https://developer.android.com/games/sdk/game-controller/controller-input). Normalize gamepad button codes, D-pad keys and hat axes, left X/Y and right Z/RZ into commands. Prefer D-pad over stick, suppress duplicate key/hat reports per device, use the dominant axis and respect the device's flat range. Trial values are 0.60 to engage, 0.35 to release and 360 ms before 110 ms repeats. Repeat navigation only. Require neutral after a layer change, disconnect or lost focus. Pass unrelated keyboard, media, system and IME events through.
- **Ownership.** In [MainActivity.Root](../app/src/main/java/com/shigarui/sorted/MainActivity.kt) keep one active target. Route through the focused window, including separate Compose dialog and popup roots. Give text editing and the top layer priority over the tab and pane. Handle each event once. The existing Files Back handler calls `finish()` when `navigateUp()` fails, including SAF. Give controller B its own root behavior. Keep the 600 dp rail and 720 dp two-pane thresholds.
- **Files.** [FilesScreen.kt](../app/src/main/java/com/shigarui/sorted/ui/FilesScreen.kt) has three pane layouts. Aim shoulders at `onActivePaneChange` and wait for pager settlement. The pane's `onFocus` callback currently selects a pane on clicks. It does not track row focus. Reuse the row click, `contextEntry`, `selectedPaths` and transfer callbacks across layouts. Give each row one directional stop, avoiding its nested icon and checkbox. Keep both accessible to touch and assistive technology.
- **Restoration.** Save position per pane, storage, folder, archive path/internal directory and search. Prefer stable entry identity over the current path-plus-index list key. Resolve it against the latest entries, scroll it into composition and request focus. Fall back to the closest surviving row or a safe header on empty/error. Coordinate with the current `scrollToItem(0)` path effect. See [Compose focus restoration](https://developer.android.com/develop/ui/compose/touch-input/focus/focus-restoration).
- **Overflow.** Share one indicator across [LazyListState](https://developer.android.com/reference/kotlin/androidx/compose/foundation/lazy/LazyListState) and ordinary scroll states. Read `canScrollBackward` and `canScrollForward` after layout. For file rows also compare visible item bounds with the usable viewport so the 76 dp trailing padding alone cannot signal more files. The Niagara scroller's six-entry and two-section checks measure alphabet coverage only. Apply the same pattern to drawer lists, dropdowns, the scrollable item dialog, rule chips, Manual and the nested backup picker.

## Delivery and checks

1. **Files pilot.** Add the input mapper, pane cursor, menu ownership, overflow cues, guide and copy review together. Update the built-in Manual when shipping. Test on a handheld before extending the mappings to other screens.
2. **Remaining surfaces.** Cover the routes above, button remapping and first-run setup. Retain touch, drag, keyboard and screen reader support. No extra Android library is proposed.

Append `#check` to the preview URL to run its browser assertions. They use synthetic inputs and compare a three-row viewport with one that clips the last pixel. Before shipping Android support, verify the following separately.

- **Input tests** — key-only and hat-only D-pad, dual reports, diagonal drift, held A and X, repeat timing, disconnect while held and reconnect at neutral.
- **Compose tests** — zero rows, exact fit, one clipped row, padding only, top/middle/end, a horizontal chip off screen, long text, an empty search and a modal over a scrolling list. Assert focus, hints and no input leakage.
- **Hardware pass** — use built-in handheld controls and a Bluetooth pad, compact portrait, short landscape, stacked panes and an unfolded Fold. Copy disposable files between panes, compare contents, cancel a move, back out of a delete, browse a ZIP, return from a picker and remove a drive during review. Check focus after resort, rotation, fold and touch-to-pad switching. Repeat at large font size.
