// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! `paradox bench`: times reads through the archive VFS and, given an unpacked copy of the same
//! files, times the same reads from that copy and checks every byte is identical.

use std::fs::File;
use std::io::Read;
use std::path::PathBuf;
use std::time::Instant;

use paradox_core::{drop_os_file_cache, ParadoxError as GpackError, ParadoxVfs as GpackVfs, Result};

use crate::fmt_bytes;

pub struct Options {
    pub archive: PathBuf,
    pub cache_mb: usize,
    pub raw_dir: Option<PathBuf>,
    pub read_kb: usize,
    pub random_reads: usize,
    pub random_kb: usize,
    pub cold: bool,
}

#[cfg(unix)]
fn read_at(file: &File, buf: &mut [u8], offset: u64) -> std::io::Result<usize> {
    std::os::unix::fs::FileExt::read_at(file, buf, offset)
}

#[cfg(windows)]
fn read_at(file: &File, buf: &mut [u8], offset: u64) -> std::io::Result<usize> {
    std::os::windows::fs::FileExt::seek_read(file, buf, offset)
}

/// Deterministic xorshift, so both sources get the very same random reads.
struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
}

struct Timing {
    seconds: f64,
    bytes: u64,
}

impl Timing {
    fn mb_per_s(&self) -> f64 {
        self.bytes as f64 / (1024.0 * 1024.0) / self.seconds.max(1e-9)
    }
}

pub fn run(options: &Options) -> Result<()> {
    let vfs = GpackVfs::mount(&options.archive, None, options.cache_mb * 1024 * 1024)?;
    let files: Vec<(String, u64)> = vfs
        .manifest()
        .files
        .iter()
        .filter(|f| f.size > 0)
        .map(|f| (f.path.clone(), f.size))
        .collect();
    let total: u64 = files.iter().map(|(_, size)| size).sum();
    if files.is_empty() {
        return Err(GpackError::NotFound("archive holds no non-empty files".into()));
    }

    let raw_paths: Option<Vec<PathBuf>> = match &options.raw_dir {
        None => None,
        Some(dir) => Some(
            files
                .iter()
                .map(|(path, size)| {
                    let full = dir.join(path);
                    match std::fs::metadata(&full) {
                        Ok(meta) if meta.len() == *size => Ok(full),
                        Ok(meta) => Err(GpackError::Corrupted(format!(
                            "{} is {} bytes, the archive copy is {size}",
                            full.display(),
                            meta.len()
                        ))),
                        Err(e) => Err(GpackError::NotFound(format!("{}: {e}", full.display()))),
                    }
                })
                .collect::<Result<_>>()?,
        ),
    };

    let drop_raw = |paths: &[PathBuf]| -> Result<()> {
        for path in paths {
            drop_os_file_cache(&File::open(path)?);
        }
        Ok(())
    };

    let mut buf = vec![0u8; options.read_kb.max(1) * 1024];

    // Sequential: every file start to end, in `read_kb` reads.
    let raw_seq = match &raw_paths {
        None => None,
        Some(paths) => {
            if options.cold {
                drop_raw(paths)?;
            }
            let start = Instant::now();
            let mut bytes = 0u64;
            for path in paths {
                let mut file = File::open(path)?;
                loop {
                    let n = file.read(&mut buf)?;
                    if n == 0 {
                        break;
                    }
                    bytes += n as u64;
                }
            }
            Some(Timing { seconds: start.elapsed().as_secs_f64(), bytes })
        }
    };

    if options.cold {
        vfs.drop_caches();
    }
    let start = Instant::now();
    let mut bytes = 0u64;
    for (path, _) in &files {
        let handle = vfs.open_read(path)?;
        loop {
            let n = vfs.read(handle, &mut buf)?;
            if n == 0 {
                break;
            }
            bytes += n as u64;
        }
        vfs.close(handle)?;
    }
    let gpack_seq = Timing { seconds: start.elapsed().as_secs_f64(), bytes };
    let seq_stats = vfs.stats();

    // Random: reads of `random_kb` at random offsets, files picked in proportion to their size.
    let mut prefix = Vec::with_capacity(files.len());
    let mut acc = 0u64;
    for (_, size) in &files {
        acc += size;
        prefix.push(acc);
    }
    let mut rng = Rng(0x2545_F491_4F6C_DD1D);
    let reads: Vec<(usize, u64)> = (0..options.random_reads)
        .map(|_| {
            let at = rng.next() % total;
            let index = prefix.partition_point(|&end| end <= at);
            let start = prefix[index] - files[index].1;
            (index, at - start)
        })
        .collect();
    let mut small = vec![0u8; options.random_kb.max(1) * 1024];

    let raw_rand = match &raw_paths {
        None => None,
        Some(paths) => {
            if options.cold {
                drop_raw(paths)?;
            }
            let handles: Vec<File> = paths.iter().map(File::open).collect::<std::io::Result<_>>()?;
            let start = Instant::now();
            let mut bytes = 0u64;
            for &(index, offset) in &reads {
                bytes += read_at(&handles[index], &mut small, offset)? as u64;
            }
            Some(Timing { seconds: start.elapsed().as_secs_f64(), bytes })
        }
    };

    if options.cold {
        vfs.drop_caches();
    }
    let handles: Vec<u64> = files.iter().map(|(path, _)| vfs.open_read(path)).collect::<Result<_>>()?;
    let start = Instant::now();
    let mut bytes = 0u64;
    for &(index, offset) in &reads {
        bytes += vfs.pread(handles[index], offset, &mut small)? as u64;
    }
    let gpack_rand = Timing { seconds: start.elapsed().as_secs_f64(), bytes };

    // Untimed: every byte read through the VFS must equal the unpacked file.
    let mut mismatched = Vec::new();
    if let Some(paths) = &raw_paths {
        let mut theirs = vec![0u8; buf.len()];
        for (i, path) in paths.iter().enumerate() {
            let mut file = File::open(path)?;
            let mut offset = 0u64;
            loop {
                let n = vfs.pread(handles[i], offset, &mut buf)?;
                let mut filled = 0;
                while filled < n {
                    let m = file.read(&mut theirs[filled..n])?;
                    if m == 0 {
                        break;
                    }
                    filled += m;
                }
                if filled != n || buf[..n] != theirs[..n] {
                    mismatched.push(files[i].0.clone());
                    break;
                }
                if n == 0 {
                    break;
                }
                offset += n as u64;
            }
        }
    }
    for handle in handles {
        vfs.close(handle)?;
    }

    let archive_bytes = std::fs::metadata(&options.archive)?.len();
    println!("=== GPACK VFS Benchmark ===");
    println!("Archive        : {}", options.archive.display());
    println!(
        "Contents       : {} files, {} unpacked, {} as .paradox",
        files.len(),
        fmt_bytes(total),
        fmt_bytes(archive_bytes)
    );
    println!(
        "Mode           : {} | cache {} MiB",
        if options.cold { "cold (OS page cache dropped before each pass)" } else { "warm OS page cache" },
        options.cache_mb
    );
    let row = |label: &str, raw: &Option<Timing>, gpack: &Timing, count: usize| {
        let per_second = |t: &Timing| count as f64 / t.seconds.max(1e-9);
        match raw {
            Some(raw) => println!(
                "{label:<15}: unpacked {:>8.1} MB/s {:>9.0} reads/s | .paradox {:>8.1} MB/s {:>9.0} reads/s | .paradox/unpacked {:>5.0}%",
                raw.mb_per_s(),
                per_second(raw),
                gpack.mb_per_s(),
                per_second(gpack),
                100.0 * gpack.mb_per_s() / raw.mb_per_s().max(1e-9)
            ),
            None => println!(
                "{label:<15}: .paradox {:>8.1} MB/s {:>9.0} reads/s",
                gpack.mb_per_s(),
                per_second(gpack)
            ),
        }
    };
    let seq_reads = files
        .iter()
        .map(|(_, size)| size.div_ceil(buf.len() as u64) as usize)
        .sum();
    row(&format!("Sequential {}K", options.read_kb), &raw_seq, &gpack_seq, seq_reads);
    row(&format!("Random {}K", options.random_kb), &raw_rand, &gpack_rand, reads.len());
    println!(
        "Chunk cache    : sequential pass {} hits / {} misses, read {} from the archive",
        seq_stats.cache_hits,
        seq_stats.cache_misses,
        fmt_bytes(seq_stats.bytes_read_compressed)
    );
    if raw_paths.is_some() {
        if mismatched.is_empty() {
            println!("Bit-exact      : OK, all {} files identical to the unpacked copy", files.len());
        } else {
            println!("Bit-exact      : FAILED for {} files: {:?}", mismatched.len(), mismatched);
            return Err(GpackError::Corrupted(format!("{} files differ", mismatched.len())));
        }
    }
    Ok(())
}
