// Runs scripts made for After Effects without After Effects, then looks through the camera they made.
//   node after_effects.js <folder with camera.jsx and expected.json> ...
//
// The stand-in has only what the scripting guide describes, and only the JavaScript that ExtendScript has.
"use strict";
const fs = require("fs");
const path = require("path");
const vm = require("vm");
const assert = require("assert");

// Not in ExtendScript, which stopped at the third edition of the language.
const TOO_NEW = `
    ["forEach", "map", "filter", "reduce", "reduceRight", "some", "every", "indexOf", "lastIndexOf", "find",
     "findIndex", "fill", "includes", "flat", "flatMap", "keys", "values", "entries", "from", "at"]
        .forEach(function (name) { delete Array.prototype[name]; });
    delete String.prototype.trim; delete String.prototype.startsWith; delete String.prototype.endsWith;
    delete String.prototype.includes; delete String.prototype.repeat; delete String.prototype.padStart;
    delete Array.isArray; delete Array.from; delete Array.of; delete Function.prototype.bind;
    delete Object.keys; delete Object.assign; delete Object.create; delete Object.defineProperty;
    delete Number.isFinite; delete Number.isInteger; delete Math.hypot; delete Math.sign; delete Date.now;
    delete globalThis.JSON; delete globalThis.Map; delete globalThis.Set; delete globalThis.Promise;
    delete globalThis.Symbol; delete globalThis.console;
`;

class Property {
    constructor(size, spatial) {
        Object.assign(this, { size, spatial, keys: [], dimensionsSeparated: size === 3 && spatial });
    }
    get numKeys() { return this.keys.length; }
    setValuesAtTimes(times, values) {
        assert.strictEqual(times.length, values.length);
        assert(!this.dimensionsSeparated, "a separated position cannot be set as a whole");
        for (let i = 0; i < times.length; i++) {
            const value = values[i];
            const numbers = this.size === 1 ? [value] : Array.from({ length: value.length }, (_, n) => value[n]);
            assert.strictEqual(numbers.length, this.size);
            assert(numbers.every(Number.isFinite) && Number.isFinite(times[i]));
            assert(i === 0 || times[i] > times[i - 1], "keyframes out of order");
            this.keys.push({ time: times[i], value: numbers });
        }
    }
    spatialKey(index) {
        assert(this.spatial && index >= 1 && index <= this.keys.length, "no such keyframe");
        return this.keys[index - 1];
    }
    setSpatialAutoBezierAtKey(index, on) { this.spatialKey(index).auto = on; }
    setSpatialContinuousAtKey(index, on) { this.spatialKey(index).continuous = on; }
    setSpatialTangentsAtKey(index, before, after) {
        assert.deepStrictEqual([before.length, after.length], [3, 3]);
        this.spatialKey(index).tangents = [...before, ...after];
    }
    at(time) {
        const exact = this.keys.find((key) => Math.abs(key.time - time) < 1e-9);
        assert(exact, `no keyframe at ${time}`);
        return exact.value;
    }
}

class Markers {
    constructor() { this.list = []; }
    setValueAtTime(time, value) {
        assert(!this.list.some((marker) => marker.time === time), "a marker would be lost");
        this.list.push({ time, comment: value.comment });
    }
}

function group(parts) {
    return { property(name) { assert(name in parts, `no property ${name}`); return parts[name]; } };
}

/** What a script made. `wish` changes the program: its version, language, or a failure on the way. */
function runScript(script, wish = {}) {
    const seen = { comps: [], alerts: [], undo: 0, undoGroups: 0 };
    const AutoOrientType = { NO_AUTO_ORIENT: 1, CAMERA_OR_POINT_OF_INTEREST: 2 };
    const limit = (name, value, low, high) => {
        if (!(value >= low && value <= high)) {
            throw new Error(`After Effects error: Value ${value} out of range ${low} to ${high} (${name})`);
        }
    };
    const items = {
        addComp(name, width, height, pixelAspect, duration, frameRate) {
            limit("width", width, 4, 30000);
            limit("height", height, 4, 30000);
            limit("duration", duration, 0, 10800);
            limit("frameRate", frameRate, 1, 99);
            const comp = { name, width, height, pixelAspect, duration, frameRate, cameras: [], opened: false };
            comp.frameDuration = 1 / frameRate;
            comp.markerProperty = new Markers();
            comp.openInViewer = () => { comp.opened = true; };
            comp.remove = () => { seen.comps.splice(seen.comps.indexOf(comp), 1); };
            comp.layers = {
                addCamera(cameraName, center) {
                    if (wish.fail) { throw new Error(wish.fail); }
                    assert.strictEqual(center.length, 2);
                    const camera = { name: cameraName, autoOrient: AutoOrientType.CAMERA_OR_POINT_OF_INTEREST };
                    camera.position = new Property(3, true);
                    camera.orientation = new Property(3, true);
                    camera.zoom = new Property(1, false);
                    camera.orientation.dimensionsSeparated = false;
                    camera.property = group({
                        "ADBE Transform Group": group({
                            "ADBE Position": camera.position, "ADBE Orientation": camera.orientation,
                        }),
                        "ADBE Camera Options Group": group({ "ADBE Camera Zoom": camera.zoom }),
                    }).property;
                    comp.cameras.push(camera);
                    return camera;
                },
            };
            seen.comps.push(comp);
            return comp;
        },
    };
    const context = vm.createContext({
        app: {
            version: wish.version || "25.1x68",
            isoLanguage: wish.language || "ko_KR",
            project: { items },
            beginUndoGroup() { seen.undo++; seen.undoGroups++; },
            endUndoGroup() { seen.undo--; },
        },
        $: { locale: "en_US" },
        alert(text) { seen.alerts.push(String(text)); },
        AutoOrientType,
        MarkerValue: function (comment) { this.comment = comment; },
    });
    vm.runInContext(TOO_NEW, context);
    const before = vm.runInContext("Object.getOwnPropertyNames(this).join()", context);
    const start = process.hrtime.bigint();
    vm.runInContext(script, context, { filename: "camera.jsx" });
    seen.milliseconds = Number(process.hrtime.bigint() - start) / 1e6;
    // Other scripts share the same names.
    assert.strictEqual(vm.runInContext("Object.getOwnPropertyNames(this).join()", context), before);
    assert.strictEqual(seen.undo, 0, "an undo group was left open");
    return seen;
}

/** Turns the first axis towards the second: x to y, y to z and z to x are positive in After Effects. */
function turn(degrees, a, b) {
    const [sin, cos] = [Math.sin(degrees * Math.PI / 180), Math.cos(degrees * Math.PI / 180)];
    return [cos * a - sin * b, sin * a + cos * b];
}

/** The picture: x to the right, y down, z away. Layers turn around z, then y, then x; this goes back. */
function pixel(comp, camera, time, point) {
    let [x, y, z] = point.map((n, i) => n - camera.position.at(time)[i]);
    const [a, b, c] = camera.orientation.at(time);
    [y, z] = turn(-a, y, z);
    [z, x] = turn(-b, z, x);
    [x, y] = turn(-c, x, y);
    const zoom = camera.zoom.at(time)[0];
    return [comp.width / 2 + (x * zoom) / z, comp.height / 2 + (y * zoom) / z];
}

let largest = 0;
for (const folder of process.argv.slice(2)) {
    const script = fs.readFileSync(path.join(folder, "camera.jsx"), "latin1");
    const expected = JSON.parse(fs.readFileSync(path.join(folder, "expected.json"), "utf8"));
    const json = JSON.parse(fs.readFileSync(path.join(folder, "camera.json"), "utf8"));
    assert(/^[\n\x20-\x7e]*$/.test(script), "only plain ASCII");

    const seen = runScript(script);
    assert.deepStrictEqual(seen.alerts, []);
    assert.deepStrictEqual([seen.comps.length, seen.undoGroups], [1, 1]);
    const [comp] = seen.comps;
    const [camera] = comp.cameras;
    assert.deepStrictEqual(
        [comp.name, comp.width, comp.height, comp.pixelAspect, comp.frameRate, comp.opened, comp.cameras.length],
        [expected.name, expected.width, expected.height, 1, expected.fps, true, 1]);
    assert.strictEqual(Math.round(comp.duration * comp.frameRate), expected.frame_count);
    assert.strictEqual(camera.autoOrient, 1);
    assert(camera.position.numKeys >= expected.frame_count);

    // A place of the world as the comment of the composition says.
    const formulas = /= \[(.*), (.*), (.*)\]$/.exec(comp.comment).slice(1);
    const place = new Function("X", "Y", "Z", `return [${formulas.join()}];`);
    let error = 0;
    for (const { frame, points, pixels } of expected.frames) {
        points.forEach((point, i) => {
            const [x, y] = pixel(comp, camera, frame / expected.fps, place(...point));
            error = Math.max(error, Math.hypot(x - pixels[i][0], y - pixels[i][1]));
        });
    }
    assert(error < 1, `${folder}: ${error} pixels`);
    largest = Math.max(largest, error);

    // Between the frames at a cut the path stands still, then jumps.
    camera.position.keys.forEach((key, i) => {
        if (Math.abs(key.time * expected.fps - Math.round(key.time * expected.fps)) > 0.05) {
            assert(key.auto === false && key.continuous === false && key.tangents.every((n) => n === 0), `key ${i}`);
        }
    });

    const labels = json.markers.map((marker) => marker.label || "").filter((label) => label);
    const text = comp.markerProperty.list.map((marker) => marker.comment).join("\n");
    labels.forEach((label) => assert(text.includes(label), `no marker ${label}`));
    for (const { time } of json.markers) {
        const near = comp.markerProperty.list.some((marker) => Math.abs(marker.time - time) <= 1 / expected.fps);
        assert(near, `no marker at ${time}`);
    }

    // Trouble is told in the language of the program, and nothing half made stays.
    for (const [language, word] of [["ko_KR", "애프터이펙트"], ["en_US", "After Effects"], ["ja_JP", "After Effects"]]) {
        const old = runScript(script, { version: "13.8.1x38", language });
        assert.deepStrictEqual([old.comps.length, old.alerts.length], [0, 1]);
        assert(old.alerts[0].includes(word) && old.alerts[0].includes("14.0"));
        const broken = runScript(script, { fail: "no room", language });
        assert.deepStrictEqual([broken.comps.length, broken.alerts.length], [0, 1]);
        assert(broken.alerts[0].includes(word) && broken.alerts[0].includes("no room"));
    }
    const tooFast = runScript(script.replace(/FPS = [\d.]+;/, "FPS = 240;"));
    assert.deepStrictEqual([tooFast.comps.length, tooFast.alerts.length], [0, 1]);
    console.log(`${expected.name}: ${error.toFixed(6)} pixels, ${camera.position.numKeys} keyframes, `
        + `script ${Math.round(seen.milliseconds)} ms`);
}
console.log(`largest error ${largest.toFixed(6)} pixels, everything is right`);
