# BetterNotes – Shapes

How drawn lines become clean figures, how figures catch each other and the paper, and how they are changed
afterwards. This is the design for version 1.5; until that is released it describes what is being built, not
what the app does. What is in the app is described in `ARCHITECTURE.md`.

## Principle

Nothing here knows a constellation, and nothing is listed by case. There are features, and relations between them.

- **Features.** Every figure is made of points (ends, corners, middles of sides, centres, crossings), straight
  lines (sides) and circles (circles, arcs). The printed grid of the paper offers the same: points and lines, at
  the distance that this page has.
- **Relations** are defined between features, never between kinds of shapes: a point lies on a point, a line or a
  circle; a line or a circle touches a circle; lines are parallel or square to each other; lengths or radii are the
  same; a direction is a multiple of 15 degrees; a length is a whole number of squares.
- **Choice.** A hand draws something that almost fulfils some of these. Those, and only those, are made exact,
  all that fit together at the same time, and the drawing is moved as little as possible for it.
- **Reach.** How far a hand may have been off is no constant. It follows from the zoom, from how roughly this
  line was drawn, from the size of the figure and from how close together the targets are.

What was meant when much is possible is weighed, not ranked. For a relation speaks how rarely a hand comes that near by
accident: a corner of another figure is rare, a line of squared paper is everywhere. Against it speaks how far the figure
would have to move, measured in what a hand is off. Where many targets are close together each says less. What holds
already is a little surer than what is new, and one relation that is true makes the next one of its sort more likely: three
square corners are no accident. Every other number, also how far something reaches, follows from these few.

Whoever means the squares of the paper means one of them, however large they are shown. Where they are large on the glass
only what is near a line goes there. Where they are hardly larger than what a hand is off, as on a phone that shows a page
as wide as it is, everything goes to the nearest one, which is never farther than that hand is off.
Lines count as they are seen: only as far as they are printed, and of lines that are too close together to be told apart
only every second one, or every fourth. An imported PDF has no lines that anything here knows of, whatever is printed on
it.

A circle that touches four lines, the altitude of a triangle or a tangent are named nowhere in the code. They
follow. The test for that: the same scene moved, turned and scaled at random, without a grid, has to end in the
same relations. A `match` over kinds of shapes in the code for relations is a defect.

Recognition works the same way. A stroke is described by the simplest description that explains it as exactly as the
hand draws: straight pieces and arcs, a smooth curve or an ellipse, open or closed, each piece at a price.
Rectangle, square, star or stairs are paths whose own sides fulfil relations; the kind is only a name.

## Behaviour

- A figure is made only when the pen rests at the end of a stroke, or by the shape tool. Writing never becomes one.
- A rest on the way that gave nothing does not end the matter: the next rest is looked at again.
- The first undo gives back the line as it was drawn, the second one removes it.
- What has caught lets go when it is pulled a little farther. A fast hand is not caught, and zooming in makes the
  work finer. One switch turns catching off; a figure keeps its own clean form then.
- A figure is selected by a tap of the finger on its line, or by resting the pen on it, and is changed at its
  handles: every node of a path, the corners of a rectangle, the axes of an ellipse. One pull is one undo step.
- Lengths and angles are shown only while something is in the hand. They are never ink and never exported.

## Pages stay readable

The format of the page files does not change, because an unknown kind of shape makes an older version call the
page damaged.

- Straight open paths with bends are stored as `Line` with three or more points, closed ones as `Triangle`,
  `Rectangle` or `Polygon`. Older versions draw exactly these points.
- Anything with a curve is stored as an evenly wide polyline without a shape, with the flag `STROKE_CURVE`; the
  samples that are nodes are marked. Older versions draw, move and scale it. A piece that was cut from it is plain ink.
