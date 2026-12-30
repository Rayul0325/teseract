//! Recordings as folders: making, listing, renaming, markers, ending after a break, resource packs.

use std::collections::HashSet;
use std::fs::{File, OpenOptions};
use std::io::{self, ErrorKind, Read};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use teseract_core::{
    Color, Error, ImportedFrom, Item, Marker, MarkerId, NotBrought, RECORDING_FORMAT_VERSION, RecordingId,
    RecordingInfo, RecordingState, Text, Timestamp, TrashItemId, WorldKind,
};

use crate::block::{Block, Blocks, FileKind, Source};
use crate::files::{self, Access, failed};
use crate::folder::{too_new, write_json};
use crate::game::{GameReader, StartState};
use crate::places::Part;
use crate::summary::SummaryReader;
use crate::writer::{
    Keep, Position, RecordingFiles, RecordingWriter, add_jump, pack_jump, readable_length, saved_position,
};
use crate::{Listing, Shared, Store, lock};

const INFO: &str = "info.json";
/// Ending of a resource pack that is not whole yet.
const PART: &str = "part";

pub(crate) const fn file_name(kind: FileKind) -> &'static str {
    match kind {
        FileKind::Game => "game.tsr",
        FileKind::Jumps => "jumps.tsr",
        FileKind::Summary => "summary.tsr",
    }
}

/// Whether this file of a recording can be made anew from the rest: its restart points, also old ones.
pub(crate) fn is_derived(path: &Path) -> bool {
    let name = files::name_of(path);
    name.strip_prefix("old-").unwrap_or(name) == file_name(FileKind::Jumps)
}

/// What is known when a recording begins.
#[derive(Debug, Clone, PartialEq, Eq)]
#[allow(missing_docs)]
pub struct NewRecording {
    /// The game makes it up, so that it can record while no core is there.
    pub id: RecordingId,
    pub name: String,
    pub created_at: Timestamp,
    pub mc_version: String,
    pub adapter: String,
    pub adapter_version: String,
    pub world_kind: WorldKind,
    /// Only for multiplayer.
    pub server_address: Option<String>,
}

/// A recording that was cut off.
#[derive(Debug, Clone, PartialEq)]
pub struct Interrupted {
    /// Its facts.
    pub info: RecordingInfo,
    /// From where its game must send again. An error if the game data cannot be read at all: then only
    /// [`Store::recover_recording`] is left, which saves the rest, such as the summary.
    pub position: Result<Position, Error>,
}

/// `info.json`
#[derive(Debug, Clone, Serialize, Deserialize)]
pub(crate) struct InfoFile {
    #[serde(flatten)]
    pub info: RecordingInfo,
    /// Content hashes of the server resource packs it needs.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub packs: Vec<String>,
}

/// Reads the `info.json` of a recording folder. `None` if there is none.
pub(crate) fn read_info(folder: &Path) -> Result<Option<InfoFile>, Error> {
    let path = folder.join(INFO);
    let Some(bytes) = files::read(&path)? else { return Ok(None) };
    let wrong = |error: serde_json::Error| Error::internal(format!("{}: {error}", path.display()));
    let json: serde_json::Value = serde_json::from_slice(&bytes).map_err(wrong)?;
    if json["format_version"].as_u64().is_some_and(|version| version > u64::from(RECORDING_FORMAT_VERSION)) {
        return Err(too_new(json["name"].as_str().unwrap_or_else(|| files::name_of(folder))));
    }
    serde_json::from_value(json).map(Some).map_err(wrong)
}

pub(crate) fn write_info(folder: &Path, info: &InfoFile) -> Result<(), Error> {
    write_json(&folder.join(INFO), info, Access::Normal)
}

pub(crate) const fn is_unfinished(state: RecordingState) -> bool {
    matches!(state, RecordingState::Recording | RecordingState::Paused)
}

pub(crate) fn no_recording(id: RecordingId) -> Error {
    Error::NotFound { what: Item::Recording, id: id.to_string() }
}

impl Shared {
    pub(crate) fn recording_folder(&self, id: RecordingId) -> PathBuf {
        self.folder_in(&self.places().path(Part::Recordings), id)
    }

    fn folder_in(&self, place: &Path, id: RecordingId) -> PathBuf {
        if lock(&self.aside).contains(&id) {
            files::temp_for(place, &id.0)
        } else {
            place.join(id.to_string())
        }
    }

    /// Opens a file of a recording for one read. It is not kept open, so the recording can be moved or deleted
    /// at any time on every system.
    pub(crate) fn with_file<T>(
        &self,
        id: RecordingId,
        kind: FileKind,
        action: impl FnOnce(&mut Source) -> Result<T, Error>,
    ) -> Result<T, Error> {
        let mut folder = self.recording_folder(id);
        let mut result = Source::open(folder.join(file_name(kind)), kind);
        if result.as_ref().is_err_and(|error| error.kind() == ErrorKind::NotFound) {
            // Perhaps it was moved to another disk just now.
            folder = self.recording_folder(id);
            result = Source::open(folder.join(file_name(kind)), kind);
        }
        let path = folder.join(file_name(kind));
        match result {
            Ok(mut file) => action(&mut file),
            Err(error) if error.kind() == ErrorKind::NotFound && !folder.exists() => {
                self.places().reach(Part::Recordings)?;
                Err(no_recording(id))
            }
            Err(error) => Err(failed(&path)(error)),
        }
    }

    /// The info of a recording that is not in the trash, as it is in the file. The length counts only after the
    /// recording has ended.
    pub(crate) fn stored_info(&self, id: RecordingId) -> Result<InfoFile, Error> {
        let folder = self.folder_in(&self.places().reach(Part::Recordings)?, id);
        read_info(&folder)?.ok_or_else(|| no_recording(id))
    }

    /// The same with the present length.
    pub(crate) fn info_file(&self, id: RecordingId) -> Result<InfoFile, Error> {
        let mut file = self.stored_info(id)?;
        file.info = self.with_live_length(file.info);
        Ok(file)
    }

    /// While recording, the length is what was handed over. After a break, it is what is on the disk.
    pub(crate) fn with_live_length(&self, mut info: RecordingInfo) -> RecordingInfo {
        if is_unfinished(info.state) {
            let lane = lock(&self.active).get(&info.id).cloned().flatten();
            info.duration_ticks = match lane {
                Some(lane) => lane.accepted().ticks,
                None => self
                    .with_file(info.id, FileKind::Summary, |file| Blocks::find(file, FileKind::Summary))
                    .map_or(0, |blocks| blocks.list.last().map_or(0, Block::end)),
            };
        }
        info
    }

    pub(crate) fn recordings(&self) -> Result<Listing<RecordingInfo>, Error> {
        let mut found = Listing::default();
        for folder in recording_folders(&self.places().reach(Part::Recordings)?)? {
            match read_info(&folder) {
                Ok(Some(file)) => found.items.push(self.with_live_length(file.info)),
                Ok(None) => found.problems.push(failed(&folder.join(INFO))(ErrorKind::NotFound.into())),
                Err(error) => found.problems.push(error),
            }
        }
        found.items.sort_by_key(|info| std::cmp::Reverse(info.created_at));
        Ok(found)
    }

    /// Recordings that have not ended, newest first.
    pub(crate) fn unfinished(&self) -> Result<Vec<RecordingInfo>, Error> {
        Ok(self.recordings()?.items.into_iter().filter(|info| is_unfinished(info.state)).collect())
    }

    /// Reads, changes and writes the info of a recording. Nobody else changes it meanwhile.
    pub(crate) fn change_info<T>(
        &self,
        id: RecordingId,
        change: impl FnOnce(&mut InfoFile) -> Result<T, Error>,
    ) -> Result<(RecordingInfo, T), Error> {
        let _change = lock(&self.change);
        let mut file = self.stored_info(id)?;
        let answer = change(&mut file)?;
        write_info(&self.recording_folder(id), &file)?;
        Ok((file.info, answer))
    }

    pub(crate) fn change_state(
        &self,
        id: RecordingId,
        state: RecordingState,
        length: Option<u64>,
    ) -> Result<RecordingInfo, Error> {
        let change = |file: &mut InfoFile| {
            let info = &mut file.info;
            if info.state != state && !info.state.can_become(state) {
                return Err(match info.state {
                    RecordingState::Recording => Error::RecordingActive { name: info.name.clone() },
                    _ => Error::NotRecording,
                });
            }
            info.state = state;
            info.duration_ticks = length.unwrap_or(info.duration_ticks);
            Ok(())
        };
        self.change_info(id, change).map(|(info, ())| info)
    }
}

/// The folders in `place` that are named like a recording.
pub(crate) fn recording_folders(place: &Path) -> Result<Vec<PathBuf>, Error> {
    let all = files::entries(place).map_err(failed(place))?;
    Ok(all.into_iter().filter(|path| files::name_of(path).parse::<RecordingId>().is_ok()).collect())
}

impl NewRecording {
    fn info(self, imported_from: Option<ImportedFrom>) -> Result<RecordingInfo, Error> {
        Ok(RecordingInfo {
            id: self.id,
            format_version: RECORDING_FORMAT_VERSION,
            name: good_name(&self.name)?,
            created_at: self.created_at,
            duration_ticks: 0,
            mc_version: self.mc_version,
            adapter: self.adapter,
            adapter_version: self.adapter_version,
            world_kind: self.world_kind,
            server_address: self.server_address,
            state: RecordingState::Recording,
            markers: Vec::new(),
            imported_from,
        })
    }
}

/// Everything a new recording has on the disk.
fn make_folder(folder: &Path, info: &RecordingInfo) -> Result<(), Error> {
    files::create_folder(&folder.join("scenes")).map_err(failed(folder))?;
    drop(RecordingFiles::open(folder, Keep::WholeSteps)?);
    write_info(folder, &InfoFile { info: info.clone(), packs: Vec::new() })
}

impl Store {
    /// Begins a recording. If this one was begun already and was interrupted, goes on with it.
    pub fn create_recording(&self, new: NewRecording) -> Result<RecordingWriter, Error> {
        match self.state_of(new.id)? {
            Some(state) if is_unfinished(state) => return self.continue_recording(new.id, 0),
            Some(_) => return Err(Error::NotRecording),
            None => {}
        }
        let info = new.info(None)?;
        {
            let _change = lock(&self.shared.change);
            let place = self.shared.places().reach(Part::Recordings)?;
            // The folder gets its name when everything is in it, so there is never half a recording.
            let temp = files::temp_in(&place);
            let made = make_folder(&temp, &info).and_then(|()| {
                files::rename(&temp, &place.join(info.id.to_string())).map_err(failed(&place))
            });
            if let Err(error) = made {
                let _ = files::remove(&temp);
                return Err(error);
            }
        }
        self.continue_recording(info.id, 0)
    }

    /// Begins a recording that is brought in from another mod. Nobody else sees it, and nothing of it is left if this core
    /// stops, until [`Store::publish_import`].
    pub fn begin_import(&self, new: NewRecording, from: ImportedFrom) -> Result<RecordingWriter, Error> {
        if self.state_of(new.id)?.is_some() {
            return Err(Error::internal("this recording is there already"));
        }
        let (id, info) = (new.id, new.info(Some(from))?);
        {
            let _change = lock(&self.shared.change);
            let place = self.shared.places().reach(Part::Recordings)?;
            let temp = files::temp_for(&place, &id.0);
            if let Err(error) = make_folder(&temp, &info) {
                let _ = files::remove(&temp);
                return Err(error);
            }
            lock(&self.shared.aside).insert(id);
        }
        self.continue_recording(id, 0).inspect_err(|_| self.drop_import(id))
    }

    /// The import is complete and its writer has finished: from now on it is a recording like any other. `without` is what could
    /// not come along. A marker behind the end is left out.
    pub fn publish_import(
        &self,
        id: RecordingId,
        without: Vec<NotBrought>,
        markers: Vec<Marker>,
    ) -> Result<RecordingInfo, Error> {
        let (info, ()) = self.shared.change_info(id, |file| {
            if is_unfinished(file.info.state) {
                return Err(Error::RecordingActive { name: file.info.name.clone() });
            }
            if let Some(from) = &mut file.info.imported_from {
                from.without = without;
            }
            let length = file.info.duration_ticks;
            file.info.markers.extend(
                markers
                    .into_iter()
                    .filter(|marker| marker.tick <= length)
                    .map(|marker| Marker { label: marker.label.and_then(cleaned), ..marker }),
            );
            file.info.markers.sort_by_key(|marker| marker.tick);
            Ok(())
        })?;
        let _change = lock(&self.shared.change);
        let place = self.shared.places().reach(Part::Recordings)?;
        let temp = files::temp_for(&place, &id.0);
        files::rename(&temp, &place.join(id.to_string())).map_err(failed(&temp))?;
        lock(&self.shared.aside).remove(&id);
        Ok(info)
    }

    /// Clears away an import that was not finished. Does nothing to any other recording: only [`Store::empty_trash`] removes
    /// those. The writer must be gone.
    pub fn drop_import(&self, id: RecordingId) {
        let _change = lock(&self.shared.change);
        if !lock(&self.shared.aside).contains(&id) {
            return;
        }
        // If it cannot be removed now, the next core does it.
        let _ = files::remove(&files::temp_for(&self.shared.places().path(Part::Recordings), &id.0));
        lock(&self.shared.aside).remove(&id);
    }

    /// Recordings that were cut off when an earlier core stopped, each with the position from which its game must
    /// send again. Wait a while for the game. When it sends again, call [`Store::continue_recording`]; if it does
    /// not come or no longer has the step, [`Store::recover_recording`]. Until then nothing in the files changes.
    pub fn interrupted_recordings(&self) -> Result<Vec<Interrupted>, Error> {
        let mut all = self.shared.unfinished()?;
        {
            let active = lock(&self.shared.active);
            all.retain(|info| !active.contains_key(&info.id));
        }
        let look = |info: RecordingInfo| Interrupted {
            position: saved_position(&self.shared.recording_folder(info.id)),
            info,
        };
        Ok(all.into_iter().map(look).collect())
    }

    /// The state of a recording, also of one in the trash. `None` if nobody ever heard of it.
    pub fn state_of(&self, id: RecordingId) -> Result<Option<RecordingState>, Error> {
        match self.shared.stored_info(id) {
            Ok(file) => Ok(Some(file.info.state)),
            Err(Error::NotFound { .. }) => self.shared.state_in_trash(id),
            Err(error) => Err(error),
        }
    }

    /// Goes on with an interrupted recording after the last step that is wholly on the disk. The game sends
    /// again from step `accepted().step`; also if the recording is paused, because it may have been paused only
    /// after that step.
    ///
    /// `step` is the one the game is sending now. If it is later than the one asked for, the game has forgotten
    /// some that are missing here: this fails, nothing changes, and [`Store::recover_recording`] saves the most.
    ///
    /// Damaged parts of the files before that step stay as they are, and so does everything between and behind
    /// them; see [`GameReader::gaps`] and [`SummaryReader::gaps`]. If the disk cannot be read, this fails and
    /// nothing changes.
    pub fn continue_recording(&self, id: RecordingId, step: u64) -> Result<RecordingWriter, Error> {
        RecordingWriter::start(self.shared.claim(id)?, step, self.write_every())
    }

    /// Ends an interrupted recording whose game did not come back. Keeps everything that can be read, also the
    /// beginning of the last write, and cuts nothing off.
    ///
    /// If the disk cannot be read, this fails and nothing changes: call it again a little later. If the same place
    /// fails for the third time while the rest can be read, it counts as a gap. Then only the state is saved, and
    /// the files stay exactly as they are.
    pub fn recover_recording(&self, id: RecordingId) -> Result<RecordingInfo, Error> {
        let _claim = self.shared.claim(id)?;
        let folder = self.shared.recording_folder(id);
        let length = match RecordingFiles::open(&folder, Keep::Everything) {
            Ok(files) => files.finish(),
            Err(error) if self.shared.keeps_failing(id, &error) => readable_length(&folder)?,
            Err(error) => return Err(error),
        };
        lock(&self.shared.failures).remove(&id);
        self.shared.change_state(id, RecordingState::Recovered, Some(length))
    }

    fn write_every(&self) -> Duration {
        let seconds = self.settings().map_or(5, |loaded| loaded.settings.advanced.record_flush_seconds);
        Duration::from_secs(u64::from(seconds.max(1)))
    }

    /// Every recording outside the trash, newest first: `recordings_list`.
    pub fn recordings(&self) -> Result<Listing<RecordingInfo>, Error> {
        let mut found = self.shared.recordings()?;
        // A cancelled one is here only because it could not be moved to the trash. Tries once more.
        found.items.retain(|info| {
            info.state != RecordingState::Cancelled || self.shared.trash_recording(info.id).is_err()
        });
        Ok(found)
    }

    /// One recording: `recording_info`.
    pub fn recording(&self, id: RecordingId) -> Result<RecordingInfo, Error> {
        self.shared.info_file(id).map(|file| file.info)
    }

    /// Gives a recording another name.
    pub fn rename_recording(&self, id: RecordingId, name: &str) -> Result<RecordingInfo, Error> {
        let name = good_name(name)?;
        let change = |file: &mut InfoFile| {
            file.info.name = name;
            Ok(())
        };
        self.shared.change_info(id, change).map(|(info, ())| self.shared.with_live_length(info))
    }

    /// Adds a marker, in a recording of any state. One with this id that is there already stays as it is, so the
    /// game can send it twice.
    pub fn add_marker(&self, id: RecordingId, marker: Marker) -> Result<Marker, Error> {
        let marker = Marker { label: marker.label.and_then(cleaned), ..marker };
        let add = |file: &mut InfoFile| {
            if let Some(known) = file.info.markers.iter().find(|other| other.id == marker.id) {
                return Ok(known.clone());
            }
            // While recording, a marker may come before the summary of its tick.
            let (length, tick) = (file.info.duration_ticks, marker.tick);
            if tick > length && !is_unfinished(file.info.state) {
                return Err(Error::invalid(
                    Text::new(
                        format!("녹화본의 끝({length}틱)보다 뒤예요({tick}틱)."),
                        format!("Tick {tick} is after the end of the recording (tick {length})."),
                    ),
                    Text::new(
                        format!("0부터 {length} 사이의 틱을 넣어 주세요."),
                        format!("Use a tick from 0 to {length}."),
                    ),
                ));
            }
            let place = file.info.markers.partition_point(|other| other.tick <= tick);
            file.info.markers.insert(place, marker.clone());
            Ok(marker)
        };
        self.shared.change_info(id, add).map(|(_, marker)| marker)
    }

    /// Changes the name or color of a marker. What is `None` stays; an empty name takes the name away.
    pub fn update_marker(
        &self,
        id: RecordingId,
        marker: MarkerId,
        label: Option<String>,
        color: Option<Color>,
    ) -> Result<Marker, Error> {
        let update = |file: &mut InfoFile| {
            let found = file.info.markers.iter_mut().find(|other| other.id == marker);
            let found = found.ok_or_else(|| no_marker(marker))?;
            if let Some(label) = label {
                found.label = cleaned(label);
            }
            if let Some(color) = color {
                found.color = color;
            }
            Ok(found.clone())
        };
        self.shared.change_info(id, update).map(|(_, marker)| marker)
    }

    /// Removes a marker.
    pub fn remove_marker(&self, id: RecordingId, marker: MarkerId) -> Result<(), Error> {
        let remove = |file: &mut InfoFile| {
            let before = file.info.markers.len();
            file.info.markers.retain(|other| other.id != marker);
            if file.info.markers.len() < before { Ok(()) } else { Err(no_marker(marker)) }
        };
        self.shared.change_info(id, remove).map(|_| ())
    }

    /// Opens the game data for replaying.
    pub fn read_game(&self, id: RecordingId) -> Result<GameReader, Error> {
        self.shared.info_file(id)?;
        GameReader::open(Arc::clone(&self.shared), id)
    }

    /// Opens the scene summary.
    pub fn read_summary(&self, id: RecordingId) -> Result<SummaryReader, Error> {
        let info = self.shared.info_file(id)?.info;
        let length = (!is_unfinished(info.state)).then_some(info.duration_ticks);
        SummaryReader::open(Arc::clone(&self.shared), id, length)
    }

    /// Adds a state to jump to, made while replaying a recording that has ended: the world at the beginning of
    /// `tick`. That must be a place between two chunks, see [`GameReader::restart_ticks`]. The recording itself
    /// stays as it is. While recording, use
    /// [`RecordingWriter::add_restart_point`].
    pub fn add_restart_point(&self, id: RecordingId, tick: u64, data: Vec<u8>) -> Result<(), Error> {
        let info = self.shared.info_file(id)?.info;
        if is_unfinished(info.state) {
            return Err(Error::RecordingActive { name: info.name });
        }
        let next = self.read_game(id)?.boundary_at(tick)?;
        let next = next.ok_or_else(|| Error::internal(format!("tick {tick} is in the middle of a chunk")))?;
        // That takes a while, and somebody may want to save a scene.
        let base = self.read_game(id)?.base_for(tick);
        let packed = pack_jump(StartState { tick, data, next }, base)?;
        let _change = lock(&self.shared.change);
        self.shared.info_file(id)?;
        add_jump(&self.shared.recording_folder(id), &packed)
    }

    /// Notes that a recording needs a server resource pack. The pack itself may come later, in parts: see
    /// [`Store::add_pack_part`]. `hash` is the SHA-256 of the file.
    pub fn need_pack(&self, id: RecordingId, hash: &str) -> Result<(), Error> {
        let hash = check_hash(hash)?;
        let note = |file: &mut InfoFile| {
            if !file.packs.contains(&hash) {
                file.packs.push(hash);
            }
            Ok(())
        };
        self.shared.change_info(id, note).map(|_| ())
    }

    /// Where to go on sending a pack: the offset of the next byte, or `None` if all of it is here. A pack is kept
    /// once, whichever recording it came with.
    pub fn next_pack_part(&self, hash: &str) -> Result<Option<u64>, Error> {
        let path = self.pack_path(hash)?;
        Ok((!path.exists()).then(|| files::size_of(&path.with_extension(PART))))
    }

    /// Adds the next part of a pack that is `size` bytes long. Answers like [`Store::next_pack_part`]. A part
    /// from another offset is passed over. If the whole is not what its hash says, this fails and the pack
    /// begins anew.
    pub fn add_pack_part(
        &self,
        hash: &str,
        size: u64,
        offset: u64,
        bytes: &[u8],
    ) -> Result<Option<u64>, Error> {
        let path = self.pack_path(hash)?;
        let part = path.with_extension(PART);
        let _one_at_a_time = lock(&self.shared.packs);
        let have = self.next_pack_part(hash)?;
        if have != Some(offset) {
            return Ok(have);
        }
        let add = || {
            let mut file = OpenOptions::new().append(true).create(true).open(&part)?;
            files::write_all(&mut file, bytes)?;
            if offset + bytes.len() as u64 == size { files::sync(&file) } else { Ok(()) }
        };
        if let Err(error) = add() {
            if offset + bytes.len() as u64 == size {
                // Nobody knows which of the earlier parts got to the disk, so the pack begins anew.
                let _ = files::remove(&part);
            } else if let Ok(file) = OpenOptions::new().write(true).open(&part) {
                // Half a part would shift everything after it.
                let _ = file.set_len(offset);
            }
            return Err(failed(&part)(error));
        }
        let have = offset + bytes.len() as u64;
        if have < size {
            return Ok(Some(have));
        }
        if have == size && hash_of(&part).map_err(failed(&part))? == *hash {
            files::rename(&part, &path).map_err(failed(&path))?;
            return Ok(None);
        }
        files::remove(&part).map_err(failed(&part))?;
        Err(Error::internal("the resource pack is not what its hash says"))
    }

    fn pack_path(&self, hash: &str) -> Result<PathBuf, Error> {
        Ok(self.shared.folder().join("packs").join(check_hash(hash)?))
    }

    /// Content hashes of the resource packs a recording needs.
    pub fn packs_of(&self, id: RecordingId) -> Result<Vec<String>, Error> {
        self.shared.info_file(id).map(|file| file.packs)
    }

    /// Opens a resource pack by its content hash.
    pub fn open_pack(&self, hash: &str) -> Result<File, Error> {
        let path = self.pack_path(hash)?;
        files::open(&path).map_err(failed(&path))
    }
}

impl Shared {
    /// Notes why a recording could not be recovered. True from the third time in a row for the same reason.
    fn keeps_failing(&self, id: RecordingId, error: &Error) -> bool {
        let mut failures = lock(&self.failures);
        let known = failures.entry(id).or_insert_with(|| (error.clone(), 0));
        if known.0 != *error {
            *known = (error.clone(), 0);
        }
        known.1 += 1;
        known.1 >= 3
    }

    /// Whether every recording there is can be seen now. If not, nobody can say what is still needed. Not so if a
    /// move left some, a disk was given up, the setting names another folder than the present one (such as after
    /// `location.toml` was deleted), or a link leads to a disk that is away.
    pub(crate) fn sees_all_recordings(&self) -> Result<bool, Error> {
        let places = self.places();
        let part = Part::Recordings;
        let wish = self.folder().folder_wish(part.setting())?;
        if places.has_more_elsewhere() || wish.is_none_or(|wish| wish.as_ref() != places.outside(part)) {
            return Ok(false);
        }
        let place = places.reach(part)?;
        let mut folders = vec![self.folder().join("trash"), places.trash_for(part), place.clone()];
        while let Some(folder) = folders.pop() {
            if files::is_dead_link(&folder) || (folder == place && !folder.is_dir()) {
                return Ok(false);
            }
            for path in files::entries(&folder).map_err(failed(&folder))? {
                if files::is_dead_link(&path) || files::is_dead_link(&path.join(crate::trash::RECORDING)) {
                    return Ok(false);
                }
            }
        }
        Ok(true)
    }

    /// Removes packs that no recording needs any more. Does nothing if some recordings
    /// [cannot be seen now](Self::sees_all_recordings).
    pub(crate) fn remove_unused_packs(&self) -> Result<(), Error> {
        // One that is being brought in may need packs that nobody else does.
        if !self.sees_all_recordings()? || !lock(&self.aside).is_empty() {
            return Ok(());
        }
        let places = self.places();
        let mut folders = recording_folders(&places.reach(Part::Recordings)?)?;
        for trash in places.trashes() {
            let items = files::entries(&trash).map_err(failed(&trash))?;
            // Others are being removed for good.
            let items = items.into_iter().filter(|item| files::name_of(item).parse::<TrashItemId>().is_ok());
            folders.extend(items.map(|item| item.join(crate::trash::RECORDING)));
        }
        let mut used = HashSet::new();
        for folder in folders {
            match read_info(&folder)? {
                Some(file) => used.extend(file.packs),
                None if files::has_name(&folder).map_err(failed(&folder))? => {
                    return Err(failed(&folder)(ErrorKind::NotFound.into()));
                }
                None => {}
            }
        }
        let _packs = lock(&self.packs);
        let packs = self.folder().join("packs");
        for path in files::entries(&packs).map_err(failed(&packs))? {
            let hash = files::name_of(&path).split('.').next().unwrap_or_default();
            if !used.contains(hash) {
                // One that is in use now goes the next time.
                let _ = files::remove(&path);
            }
        }
        Ok(())
    }
}

/// The SHA-256 of a file, in small letters.
fn hash_of(path: &Path) -> io::Result<String> {
    sha256(&mut files::open(path)?)
}

/// The SHA-256 of the rest of a file, in small letters.
pub fn sha256(file: &mut impl Read) -> io::Result<String> {
    let (mut hash, mut buffer) = (Sha256::new(), vec![0; 1 << 18]);
    loop {
        match file.read(&mut buffer)? {
            0 => return Ok(hash.finalize().iter().map(|byte| format!("{byte:02x}")).collect()),
            read => hash.update(&buffer[..read]),
        }
    }
}

/// Also keeps anything out that is no plain file name.
fn check_hash(hash: &str) -> Result<String, Error> {
    let is_small_hex = |byte: u8| matches!(byte, b'0'..=b'9' | b'a'..=b'f');
    if hash.len() == 64 && hash.bytes().all(is_small_hex) {
        Ok(hash.to_owned())
    } else {
        Err(Error::internal("this is not a content hash"))
    }
}

fn no_marker(id: MarkerId) -> Error {
    Error::NotFound { what: Item::Marker, id: id.to_string() }
}

/// Text without spaces around it, or `None` if nothing is left.
fn cleaned(text: String) -> Option<String> {
    let text = text.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

pub(crate) fn good_name(name: &str) -> Result<String, Error> {
    cleaned(name.to_owned()).ok_or_else(|| {
        Error::invalid(
            Text::new("이름이 비어 있어요.", "The name is empty."),
            Text::new("한 글자 이상 넣어 주세요.", "Use at least one letter."),
        )
    })
}
