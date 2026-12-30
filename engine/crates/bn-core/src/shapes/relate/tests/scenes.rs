//! The scenes the relations are measured with.

use super::kit::*;
use crate::shapes::Figure;

fn must(name: &'static str, off: impl Fn(&Figure, &[Figure]) -> f32 + 'static) -> (&'static str, Off) {
    (name, Box::new(off))
}

fn triangle() -> Figure {
    path(&[(0.0, 0.0), (60.0, 0.0), (17.0, -40.0)], true)
}

/// Every scene that must come out.
pub fn scenes() -> Vec<Scene> {
    let free = |name, page: Vec<Figure>, meant, must| Scene { name, page, meant, squares: None, must };
    let squared = |name, page: Vec<Figure>, meant, must| Scene { name, page, meant, squares: Some(5.0), must };
    let on_grid = |p: crate::geom::Vec2, origin: crate::geom::Vec2, step: f32| {
        let q = (p - origin) * (1.0 / (step * MM));
        (q.x - q.x.round()).hypot(q.y - q.y.round()) * step * MM
    };
    let four = |off: f32| vec![line((10.0, -8.0), (10.0, 47.0)), line((30.0, -7.0), (30.0 + off, 52.0)), line((4.0, 10.0 - off), (33.0, 10.0 - off)), line((5.0, 30.0 - 0.8 * off), (32.0, 30.0))];
    let touches = || (0..4).map(|i| must("touches", move |f, page| off_touching(f, &page[i], 0)));
    let mut all = vec![
        free("circle between lines", four(0.0), circle((20.0, 20.0), 10.0), touches().chain([must("round", |f, _| radius(f).1)]).collect()),
        free("altitude", vec![triangle()], line((17.0, -40.0), (17.0, 0.0)), vec![
            must("from the corner", |f, page| node(f, 0).distance(node(&page[0], 2))),
            must("to the side", |f, page| off_line(node(f, 1), &page[0], 0)),
            must("square", |f, page| off_square(f, 0, &page[0], 0)),
        ]),
        free("median", vec![triangle()], line((17.0, -40.0), (30.0, 0.0)), vec![
            must("from the corner", |f, page| node(f, 0).distance(node(&page[0], 2))),
            must("to the middle", |f, page| node(f, 1).distance(node(&page[0], 0).mid(node(&page[0], 1)))),
        ]),
        free("circle through corners", vec![path(&[(-20.0, 0.0), (12.0, -16.0), (12.0, 16.0)], true)], circle((0.0, 0.0), 20.0), {
            let on = (0..3).map(|i| must("through", move |f: &Figure, page: &[Figure]| (node(&page[0], i).distance(center(f)) - radius(f).0).abs()));
            on.chain([must("round", |f, _| radius(f).1)]).collect()
        }),
        free("tangent", vec![circle((0.0, 0.0), 15.0), line((60.0, 30.0), (40.0, 9.0))], line((40.0, 9.0), (8.418, -12.415)), vec![
            must("from the point", |f, page| node(f, 0).distance(node(&page[1], 1))),
            must("to the circle", |f, page| (node(f, 1).distance(center(&page[0])) - radius(&page[0]).0).abs()),
            must("touches", |f, page| (off_line(center(&page[0]), f, 0) - radius(&page[0]).0).abs()),
        ]),
        free("radius", vec![circle((0.0, 0.0), 20.0)], line((0.0, 0.0), (18.13, 8.45)), vec![
            must("from the centre", |f, page| node(f, 0).distance(center(&page[0]))),
            must("to the circle", |f, page| (node(f, 1).distance(center(&page[0])) - radius(&page[0]).0).abs()),
        ]),
        free("edge of a cube", vec![path(&[(0.0, 0.0), (30.0, 0.0), (30.0, 30.0), (0.0, 30.0)], true), line((30.0, 0.0), (42.0, -11.0))], line((0.0, 0.0), (12.0, -11.0)), vec![
            must("from the corner", |f, page| node(f, 0).distance(node(&page[0], 0))),
            must("parallel", |f, page| off_parallel(f, 0, &page[1], 0)),
            must("as long", |f, page| (length(f, 0) - length(&page[1], 0)).abs()),
        ]),
        free("last side of a triangle", vec![line((0.0, 0.0), (50.0, 6.0)), line((50.0, 6.0), (18.0, 34.0))], line((18.0, 34.0), (0.0, 0.0)), vec![
            must("closes here", |f, page| node(f, 0).distance(node(&page[1], 1))),
            must("closes there", |f, page| node(f, 1).distance(node(&page[0], 0))),
        ]),
        free("circles touch", vec![circle((0.0, 0.0), 16.0)], circle((25.0, 7.0), 9.96), vec![
            must("touches", |f, page| (center(f).distance(center(&page[0])) - radius(f).0 - radius(&page[0]).0).abs()),
            must("round", |f, _| radius(f).1),
        ]),
        free("same centre", vec![circle((0.0, 0.0), 16.0)], circle((0.0, 0.0), 25.0), vec![
            must("same centre", |f, page| center(f).distance(center(&page[0]))),
            must("round", |f, _| radius(f).1),
        ]),
        free("mirrored triangle", vec![path(&[(0.0, 0.0), (0.0, 42.0), (-26.0, 13.0)], true)], path(&[(0.0, 0.0), (0.0, 42.0), (26.0, 13.0)], true), vec![
            must("one end of the side", |f, page| node(f, 0).distance(node(&page[0], 0))),
            must("the other end", |f, page| node(f, 1).distance(node(&page[0], 1))),
            must("as long", |f, page| (length(f, 2) - length(&page[0], 2)).abs()),
            must("as long too", |f, page| (length(f, 1) - length(&page[0], 1)).abs()),
        ]),
        free("down to an axis", vec![line((-30.0, 0.0), (40.0, 0.0)), line((0.0, 25.0), (0.0, -35.0))], line((20.0, -22.0), (20.0, 0.0)), vec![
            must("to the axis", |f, page| off_line(node(f, 1), &page[0], 0)),
            must("square", |f, page| off_square(f, 0, &page[0], 0)),
        ]),
        // Where the centre of so short an arc is, a hand does not say.
        free("mark of an angle", vec![path(&[(50.0, 0.0), (0.0, 0.0), (28.0, 28.0)], false)], arc([(14.0, 0.0), (12.934, 5.358), (9.899, 9.899)]), vec![
            must("from one side", |f, page| off_line(node(f, 0), &page[0], 0)),
            must("to the other", |f, page| off_line(node(f, 2), &page[0], 1)),
        ]),
        free("half a circle on a line", vec![line((0.0, 0.0), (50.0, 0.0))], arc([(10.0, 0.0), (25.0, -15.0), (40.0, 0.0)]), vec![
            must("from the line", |f, page| off_line(node(f, 0), &page[0], 0)),
            must("to the line", |f, page| off_line(node(f, 2), &page[0], 0)),
            must("half of it", |f, page| off_line(hub(f), &page[0], 0)),
        ]),
        free("square", Vec::new(), path(&[(0.0, 0.0), (30.0, 0.0), (30.0, 30.0), (0.0, 30.0)], true), vec![
            must("square", |f, _| if f.has_right_angles() { 0.0 } else { 9.0 }),
            must("same sides", |f, _| (length(f, 0) - length(f, 1)).abs()),
        ]),
        free("rectangle", Vec::new(), path(&[(0.0, 0.0), (45.0, 0.0), (45.0, 28.0), (0.0, 28.0)], true), vec![must("square", |f, _| if f.has_right_angles() { 0.0 } else { 9.0 })]),
        free("circle alone", Vec::new(), circle((0.0, 0.0), 18.0), vec![must("round", |f, _| radius(f).1)]),
    ];
    all.push(squared("circle on squares, lines a little off", four(0.12), circle((20.0, 20.0), 10.0), {
        let near = (0..4).map(|i| must("touches as far as anybody sees", move |f: &Figure, page: &[Figure]| (off_touching(f, &page[i], 0) - 0.2 * MM).max(0.0)));
        near.chain([must("round", |f, _| radius(f).1), must("two squares", |f, _| ((radius(f).0 - 10.0 * MM).abs() - 0.15 * MM).max(0.0))]).collect()
    }));
    all.push(squared("circle on squares", four(0.0), circle((20.0, 20.0), 10.0), touches().chain([must("round", |f, _| radius(f).1), must("two squares", |f, _| (radius(f).0 - 10.0 * MM).abs())]).collect()));
    // The origin of the squares is where the placing puts it: at the origin of the scene.
    let corner = |scene: Scene| {
        let to = scene.placing(&Cast { zoom: 1.0, scale: 1.0, turn: 0.0, shift: crate::geom::vec2(0.0, 0.0), tremble: 0.0, slant: 0.0 });
        let origin = to.apply(crate::geom::vec2(0.0, 0.0));
        let n = scene.meant.handles().len();
        let more = (0..n).map(move |i| must("on the grid", move |f: &Figure, _: &[Figure]| on_grid(node(f, i), origin, 5.0)));
        let mut must = scene.must;
        must.extend(more);
        Scene { must, ..scene }
    };
    all.push(corner(squared("rectangle of squares", Vec::new(), path(&[(10.0, 15.0), (35.0, 15.0), (35.0, 30.0), (10.0, 30.0)], true), vec![must("square", |f, _| if f.has_right_angles() { 0.0 } else { 9.0 })])));
    all.push(corner(squared("line between points of the grid", Vec::new(), line((10.0, 15.0), (30.0, 40.0)), Vec::new())));
    all.push(corner(squared("triangle on squares", Vec::new(), path(&[(10.0, 15.0), (40.0, 15.0), (20.0, 40.0)], true), Vec::new())));
    all
}
