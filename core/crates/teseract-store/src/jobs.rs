//! What is kept about videos being made: one small record for each job, and a folder for the parts of a video
//! that is not finished. Only `teseract-render` knows what is in them.
//!
//! The parts lie next to the finished videos, so that they are on the disk with room for videos and go along
//! when that folder moves.

use std::fs;
use std::path::PathBuf;

use serde::Serialize;
use serde::de::DeserializeOwned;
use teseract_core::{Error, JobId};

use crate::files::{self, Access, failed};
use crate::folder::{read_json, write_json};
use crate::places::Part;
use crate::{Listing, Store};

/// Inside the exports folder.
pub(crate) const UNFINISHED: &str = ".unfinished";

impl Store {
    /// Writes the record of a job. After a crash there is the old record or the new one.
    pub fn save_job<T: Serialize>(&self, id: JobId, record: &T) -> Result<(), Error> {
        write_json(&self.job_path(id), record, Access::Normal)
    }

    /// All records, in no special order.
    pub fn jobs<T: DeserializeOwned>(&self) -> Result<Listing<T>, Error> {
        let folder = self.folder().join("jobs");
        let mut found = Listing::default();
        for path in files::entries(&folder).map_err(failed(&folder))? {
            if path.extension().is_none_or(|end| end != "json") {
                continue;
            }
            match read_json(&path) {
                Ok(record) => found.items.extend(record),
                Err(error) => found.problems.push(error),
            }
        }
        Ok(found)
    }

    /// Forgets a job. Its videos stay.
    pub fn remove_job(&self, id: JobId) -> Result<(), Error> {
        let path = self.job_path(id);
        files::remove(&path).map_err(failed(&path))
    }

    /// The folder for the parts of an unfinished video. It is made if it is not there.
    pub fn unfinished_export(&self, id: JobId) -> Result<PathBuf, Error> {
        let path = self.shared.places().reach(Part::Exports)?.join(UNFINISHED).join(id.to_string());
        files::create_folder(&path).map_err(failed(&path))?;
        Ok(path)
    }

    /// Throws the parts of a video away. Fine if there are none.
    pub fn remove_unfinished_export(&self, id: JobId) -> Result<(), Error> {
        let all = self.shared.places().reach(Part::Exports)?.join(UNFINISHED);
        let path = all.join(id.to_string());
        files::remove(&path).map_err(failed(&path))?;
        // Works only when it is empty, so that nothing is left behind after the last one.
        let _ = fs::remove_dir(&all);
        Ok(())
    }

    fn job_path(&self, id: JobId) -> PathBuf {
        self.folder().join("jobs").join(format!("{id}.json"))
    }
}
