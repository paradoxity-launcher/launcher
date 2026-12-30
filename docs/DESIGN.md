# Design

What makes the launcher feel like one thing, whatever game it wears. Read it before you change a screen, a setting, a text or a sound.

## The idea

One game is the whole screen. Its picture, its letters, its buttons, its sounds. To the left and right is the next one. A person who opens the launcher should feel that they are already in the game.

## Rules

1. **The game comes first.** No bars, no feeds, no shop. What belongs to the launcher steps back.
2. **One skeleton, many looks.** Where things stand, how they move and which button does what is the same for every game. How it looks and sounds is the game's own.
3. **Everything works with a controller,** and everything also with a finger. Whoever picks up another controller sees its buttons at once.
4. **Nothing changes by accident.** On and off is one press. A choice of several opens a list, and nothing happens until somebody picks. What can't be undone asks once, and the safe answer comes first.
5. **Never in the way of the player.** Every number can also be typed in. We warn, we don't forbid.
6. **Nothing that does nothing.** A setting a game can't change isn't there.
7. **Nothing is claimed that nobody measured.** "Estimate" and "Measured" are two different words here.
8. **Never interrupt a game.** Invites and news wait at the edge.
9. **Playing alone needs no internet.** Ever.
10. **One action, one sound.** The sounds of a game come from that game.

## Measures

The stage is 1280 × 720 units, and one unit is one dp there. Other shapes get more room at the sides or below, never larger gaps. Pages have one shape: name or tabs at the top, things on the left, what the chosen one means on the right (404 units), and the buttons at the lower right.

- Letters are at least 23.4 units high on a handheld, a finger gets at least 48 dp.
- 4:3, 16:9, 21:9, a small phone (800 × 360 dp), the smallest and the largest letters: a screen has to work in all of them. The picture tests check that.
- Weak devices: nothing is laid out again while it moves, and a blurred picture is made once.

## Words

Short sentences, plain English, no exclamation marks. Say what happens, not how it works.

| Not | But |
|---|---|
| Resolution scale (0.5x–2.0x) | Sharpness |
| Vulkan ICD override | Graphics driver |
| Error 0x5: archive integrity check failed | This file is damaged. Load it again. |
| Are you sure? | Delete this save? It can't be brought back. |

A button says what it does: "Delete", not "OK". No names of devices or chips in front of players, except where they look up their own.

## Building blocks

Launcher and in-game menu are made of the same parts. Use them, never write a second one.

| For | Use |
|---|---|
| A page | `places/Page.kt`: say how many things there are and what a press does, the rest is there |
| A list of settings | `places/LinesPage.kt` with rows from `settings` |
| A window or a question | `vm.sheets.open { Sheet(…) }` |
| Typing | `KeyboardController.ask(TextRequest(…))` |
| A button's picture | `parts/Signs.kt`: it always fits the controller in use |
| A sound | `feel/Feel.kt` |
| Colours and letters | the look in front, `LocalSkin.current`. Never a fixed colour |

## Before it is done

- [ ] It was seen on a television, a phone and a square screen, with the smallest and the largest letters
- [ ] With controller and with touch
- [ ] In the launcher's own look and in one with a skin
- [ ] Empty, full, loading, without internet, and when something goes wrong
- [ ] The words were read aloud once
