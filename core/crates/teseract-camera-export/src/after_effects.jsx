// Made by Teseract. In After Effects: File > Scripts > Run Script File. Needs CC 2017 (14.0) or later.
(function () {
var times = [], positions = [], orientations = [], zooms = [];

function add(numbers) {
    for (var i = 0; i < numbers.length; i += 8) {
        times.push(numbers[i]);
        positions.push([numbers[i + 1], numbers[i + 2], numbers[i + 3]]);
        orientations.push([numbers[i + 4], numbers[i + 5], numbers[i + 6]]);
        zooms.push(numbers[i + 7]);
    }
}

function say(korean, english) {
    var language = String(app.isoLanguage || $.locale);
    alert(language.indexOf("ko") === 0 ? korean : english, "Teseract");
}

function make(comp) {
    var frame = comp.frameDuration, i, k;
    comp.duration = FRAMES * frame;
    comp.comment = ABOUT;
    for (i = 0; i < times.length; i++) {
        times[i] *= frame;
    }

    var camera = comp.layers.addCamera("Teseract Camera", [WIDTH / 2, HEIGHT / 2]);
    camera.autoOrient = AutoOrientType.NO_AUTO_ORIENT;
    var transform = camera.property("ADBE Transform Group");
    var position = transform.property("ADBE Position");
    if (position.dimensionsSeparated) {
        position.dimensionsSeparated = false;
    }
    position.setValuesAtTimes(times, positions);
    transform.property("ADBE Orientation").setValuesAtTimes(times, orientations);
    camera.property("ADBE Camera Options Group").property("ADBE Camera Zoom").setValuesAtTimes(times, zooms);

    // Without this the path would swing out before and after a cut.
    for (i = 0; i < CUTS.length; i++) {
        for (k = CUTS[i]; k < CUTS[i] + 4; k++) {
            position.setSpatialAutoBezierAtKey(k, false);
            position.setSpatialContinuousAtKey(k, false);
            position.setSpatialTangentsAtKey(k, [0, 0, 0], [0, 0, 0]);
        }
    }
    for (i = 0; i < MARKERS.length; i++) {
        comp.markerProperty.setValueAtTime(MARKERS[i][0] * frame, new MarkerValue(MARKERS[i][1]));
    }
    comp.openInViewer();
}

//NUMBERS

if (parseFloat(app.version) < 14) {
    say(TOO_OLD[0], TOO_OLD[1]);
    return;
}
var comp = null, problem = null;
app.beginUndoGroup("Teseract Camera");
try {
    if (!app.project) {
        app.newProject();
    }
    comp = app.project.items.addComp(NAME, WIDTH, HEIGHT, 1, FRAMES / FPS, FPS);
    make(comp);
} catch (error) {
    problem = error;
    if (comp) {
        comp.remove();
    }
}
app.endUndoGroup();
if (problem) {
    say(FAILED[0] + problem, FAILED[1] + problem);
}
}());
