#[cfg(all(feature = "zlib-flate2", not(feature = "no_std")))]
use ::std::io::Read;
#[cfg(feature = "no_std")]
use alloc::{
    boxed::Box,
    format,
    string::{String, ToString},
    vec,
    vec::Vec,
};
#[cfg(feature = "no_std")]
use anyhow::anyhow;
#[cfg(all(not(feature = "zlib-flate2"), feature = "uefi-zlib"))]
use anyhow::anyhow;
use anyhow::{bail, Result};
#[cfg(all(feature = "zlib-flate2", not(feature = "no_std")))]
use flate2::read::ZlibDecoder;
use std::path::Path;

use image::{DynamicImage, GrayAlphaImage, ImageBuffer};

// Host unit tests exercise the helpers, but only Vita uses them in the engine.
#[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
mod vita;

#[cfg(target_os = "vita")]
extern "C" {
    fn rfvp_psv_bgra_to_rgba(src: *const u8, dst: *mut u8, count: usize);
    fn rfvp_psv_bgr_to_rgba(src: *const u8, dst: *mut u8, count: usize);
}

#[allow(clippy::enum_variant_names)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum TextureType {
    #[default]
    /// for background, etc...
    Single24Bit = 0,
    /// for character, etc...
    Single32Bit = 1,
    /// for parts
    Multi32Bit = 2,
    /// for mask
    Single8Bit = 3,
    /// PlayStation CLUT pictures (rfvp-psx-convert): 8-bit and 4-bit indices.
    Clut8 = 0x10,
    Clut4 = 0x11,
    /// for gaiji
    Single1Bit = 4,
}

impl TextureType {
    /// A single color picture: 24- or 32-bit, or a PlayStation CLUT picture in their place.
    pub fn is_picture(typ: Self) -> bool {
        match typ {
            Self::Single24Bit | Self::Single32Bit => true,
            #[cfg(feature = "psx")]
            Self::Clut8 | Self::Clut4 => true,
            _ => false,
        }
    }
}

impl TryFrom<u16> for TextureType {
    type Error = anyhow::Error;

    fn try_from(value: u16) -> Result<Self> {
        match value {
            0 => Ok(Self::Single24Bit),
            1 => Ok(Self::Single32Bit),
            2 => Ok(Self::Multi32Bit),
            3 => Ok(Self::Single8Bit),
            4 => Ok(Self::Single1Bit),
            #[cfg(feature = "psx")]
            0x10 => Ok(Self::Clut8),
            #[cfg(feature = "psx")]
            0x11 => Ok(Self::Clut4),
            _ => bail!("Invalid texture type: {}", value),
        }
    }
}

const HZC1_SIGNATURE: [u8; 4] = [b'h', b'z', b'c', b'1'];
const NVSG_SIGNATURE: [u8; 4] = [b'N', b'V', b'S', b'G'];

#[derive(Debug, Clone, Default)]
pub struct NvsgTexture {
    unknown1: u16,
    typ: TextureType,
    width: u16,
    height: u16,
    offset_x: u16,
    offset_y: u16,
    u: u16,
    v: u16,
    entry_count: u32,
    unknown3: u32,
    unknown4: u32,
    slices: Vec<Vec<u8>>,
    // Keep a multi-frame Vita resource in its original decompression allocation.
    #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
    packed_frames: Option<Vec<u8>>,
    #[cfg(feature = "psx")]
    clut_stride: u32,
    #[cfg(feature = "psx")]
    clut_alpha: alloc::sync::Arc<Vec<u8>>,
    name: String,
    outlen: Option<usize>,
    /// A picture stored as a plain image file (WebP/PNG/JPEG) instead of an HZC1+NVSG
    /// texture. Slimmed packs swap textures for WebP; everything downstream keeps using
    /// `get_texture`.
    #[cfg(feature = "image-formats")]
    predecoded: Option<DynamicImage>,
}

impl NvsgTexture {
    pub fn new(name: &str) -> Self {
        Self {
            unknown1: 0,
            typ: TextureType::Single24Bit,
            width: 0,
            height: 0,
            offset_x: 0,
            offset_y: 0,
            u: 0,
            v: 0,
            entry_count: 0,
            unknown3: 0,
            unknown4: 0,
            slices: vec![],
            #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
            packed_frames: None,
            #[cfg(feature = "psx")]
            clut_stride: 0,
            #[cfg(feature = "psx")]
            clut_alpha: Default::default(),
            name: name.to_string(),
            outlen: None,
            #[cfg(feature = "image-formats")]
            predecoded: None,
        }
    }

    pub fn set_name(&mut self, name: &str) {
        self.name = name.to_string();
    }

    /// Drop decoded slice data while keeping header metadata and the stored name.
    ///
    /// This matches the original engine behavior for `PartsLoad(id, nil)`: the pixel buffer
    /// is released, but header fields and the name pointer are left untouched.
    pub fn clear_slices_keep_header(&mut self) {
        self.slices.clear();
        #[cfg(feature = "image-formats")]
        {
            self.predecoded = None;
        }
        #[cfg(target_os = "vita")]
        {
            self.packed_frames = None;
        }
        self.outlen = None;
    }

    fn read_u16le(&self, buff: &[u8], offset: usize) -> Result<u16> {
        if buff.len() < offset + 2 {
            bail!("buffer too small for u16");
        }
        Ok(u16::from_le_bytes([buff[offset], buff[offset + 1]]))
    }

    fn read_u32le(&self, buff: &[u8], offset: usize) -> Result<u32> {
        if buff.len() < offset + 4 {
            bail!("buffer too small for u32");
        }
        Ok(u32::from_le_bytes([
            buff[offset],
            buff[offset + 1],
            buff[offset + 2],
            buff[offset + 3],
        ]))
    }

    pub fn get_type(&self) -> TextureType {
        self.typ
    }

    pub fn get_width(&self) -> u16 {
        self.width
    }

    pub fn get_height(&self) -> u16 {
        self.height
    }

    pub fn get_offset_x(&self) -> u16 {
        self.offset_x
    }

    pub fn get_offset_y(&self) -> u16 {
        self.offset_y
    }

    pub fn get_u(&self) -> u16 {
        self.u
    }

    pub fn get_v(&self) -> u16 {
        self.v
    }

    pub fn get_entry_count(&self) -> u32 {
        self.entry_count
    }

    pub fn read_texture<F: FnOnce(TextureType) -> bool>(
        &mut self,
        buff: &[u8],
        type_callback: F,
    ) -> Result<()> {
        // Unwrap WIMG + 32-byte NVSG wrappers prepended onto untouched `hzc1` entries
        // (e.g. 8-bit dissolve masks `graph/diss*` and 1-bit `gaiji_*` glyphs).
        let buff = if buff.len() >= 40 && &buff[..4] == b"WIMG" && buff[36..40] == HZC1_SIGNATURE {
            &buff[36..]
        } else {
            buff
        };
        // Slimmed packs keep the original 32-byte NVSG header (so offset/u/v/entry_count
        // survive) and only swap the pixel payload for WebP. `WIMG` = single picture,
        // `WMP2` = the same header followed by a WMPK multi-frame container.
        #[cfg(feature = "image-formats")]
        if buff.len() >= 36 && (&buff[..4] == b"WIMG" || &buff[..4] == b"WMP2") {
            #[cfg(not(feature = "no_std"))]
            let cache_key = SlimCacheKey::from_bytes(buff);
            #[cfg(not(feature = "no_std"))]
            if let Some(cached) = slim_cache_get(cache_key) {
                if !type_callback(cached.typ) {
                    bail!("Unexpected picture where a texture was requested");
                }
                self.unknown1 = cached.unknown1;
                self.typ = cached.typ;
                self.width = cached.width;
                self.height = cached.height;
                self.offset_x = cached.offset_x;
                self.offset_y = cached.offset_y;
                self.u = cached.u;
                self.v = cached.v;
                self.entry_count = cached.entry_count;
                self.unknown3 = cached.unknown3;
                self.unknown4 = cached.unknown4;
                self.outlen = cached.outlen;
                self.slices = cached.slices;
                self.predecoded = cached.predecoded;
                return Ok(());
            }

            let hdr = &buff[4..36];
            if hdr[..4] != NVSG_SIGNATURE {
                bail!("Invalid slim texture header");
            }
            self.unknown1 = self.read_u16le(hdr, 4)?;
            let orig_typ = self.read_u16le(hdr, 6)?;
            self.width = self.read_u16le(hdr, 8)?;
            self.height = self.read_u16le(hdr, 10)?;
            self.offset_x = self.read_u16le(hdr, 12)?;
            self.offset_y = self.read_u16le(hdr, 14)?;
            self.u = self.read_u16le(hdr, 16)?;
            self.v = self.read_u16le(hdr, 18)?;
            self.entry_count = self.read_u32le(hdr, 20)?;
            self.unknown3 = self.read_u32le(hdr, 24)?;
            self.unknown4 = self.read_u32le(hdr, 28)?;
            if self.entry_count == 0 {
                self.entry_count = 1;
            }

            let payload = &buff[36..];

            if &buff[..4] == b"WIMG" {
                if !type_callback(TextureType::Single32Bit) {
                    bail!("Unexpected picture where a texture was requested");
                }
                let img = image::load_from_memory(payload).map_err(|e| {
                    anyhow::anyhow!("slim picture decode failed ({} bytes): {e}", payload.len())
                })?;
                let img = if orig_typ == 0 { swap_rb(img) } else { img };
                self.typ = TextureType::Single32Bit;
                self.entry_count = 1;
                self.slices.clear();
                self.outlen = None;
                #[cfg(not(feature = "no_std"))]
                {
                    let approx_bytes = img.as_bytes().len();
                    slim_cache_put(
                        cache_key,
                        CachedSlimTexture {
                            unknown1: self.unknown1,
                            typ: self.typ,
                            width: self.width,
                            height: self.height,
                            offset_x: self.offset_x,
                            offset_y: self.offset_y,
                            u: self.u,
                            v: self.v,
                            entry_count: self.entry_count,
                            unknown3: self.unknown3,
                            unknown4: self.unknown4,
                            outlen: self.outlen,
                            slices: Vec::new(),
                            predecoded: Some(img.clone()),
                            approx_bytes,
                        },
                    );
                }
                self.predecoded = Some(img);
                return Ok(());
            }

            // WMP2: header + the original WMPK container, handled by the block below.
            if payload.len() >= 16 && &payload[..4] == b"WMPK" {
                let frames = self.read_u32le(payload, 4)? as usize;
                let w = self.read_u32le(payload, 8)? as usize;
                let h = self.read_u32le(payload, 12)? as usize;
                if frames == 0 || w == 0 || h == 0 {
                    bail!("Invalid WMPK header");
                }
                let table_end = 16 + frames * 4;
                if payload.len() < table_end {
                    bail!("WMPK frame table truncated");
                }
                if !type_callback(TextureType::Multi32Bit) {
                    bail!("Unexpected picture where a texture was requested");
                }
                let mut pos = table_end;
                let mut frame_slices: Vec<&[u8]> = Vec::with_capacity(frames);
                for i in 0..frames {
                    let len = self.read_u32le(payload, 16 + i * 4)? as usize;
                    if pos + len > payload.len() {
                        bail!("WMPK frame out of range");
                    }
                    frame_slices.push(&payload[pos..pos + len]);
                    pos += len;
                }
                #[cfg(not(feature = "no_std"))]
                let decoded_slices: Vec<Vec<u8>> = if frames >= 2 {
                    let workers = frames.min(4);
                    let chunk_size = (frames + workers - 1) / workers;
                    let results: Vec<Result<Vec<Vec<u8>>>> = std::thread::scope(|s| {
                        let handles: Vec<_> = frame_slices
                            .chunks(chunk_size)
                            .map(|chunk| {
                                s.spawn(move || -> Result<Vec<Vec<u8>>> {
                                    let mut out = Vec::with_capacity(chunk.len());
                                    for data in chunk {
                                        let img = image::load_from_memory(data)?;
                                        let img = if orig_typ == 0 { swap_rb(img) } else { img };
                                        out.push(img.to_rgba8().into_raw());
                                    }
                                    Ok(out)
                                })
                            })
                            .collect();
                        handles
                            .into_iter()
                            .map(|h| {
                                h.join().unwrap_or_else(|_| {
                                    Err(anyhow::anyhow!("WMP2 decode thread panicked"))
                                })
                            })
                            .collect()
                    });
                    let mut all = Vec::with_capacity(frames);
                    for r in results {
                        all.extend(r?);
                    }
                    all
                } else {
                    let mut all = Vec::with_capacity(frames);
                    for data in &frame_slices {
                        let img = image::load_from_memory(data)?;
                        let img = if orig_typ == 0 { swap_rb(img) } else { img };
                        all.push(img.to_rgba8().into_raw());
                    }
                    all
                };
                #[cfg(feature = "no_std")]
                let decoded_slices: Vec<Vec<u8>> = {
                    let mut all = Vec::with_capacity(frames);
                    for data in &frame_slices {
                        let img = image::load_from_memory(data)?;
                        let img = if orig_typ == 0 { swap_rb(img) } else { img };
                        all.push(img.to_rgba8().into_raw());
                    }
                    all
                };
                self.typ = TextureType::Multi32Bit;
                self.width = u16::try_from(w).unwrap_or(u16::MAX);
                self.height = u16::try_from(h).unwrap_or(u16::MAX);
                self.entry_count = u32::try_from(frames)?;
                self.predecoded = None;
                self.outlen = Some(w * h * 4 * frames);
                #[cfg(not(feature = "no_std"))]
                {
                    let approx_bytes: usize = decoded_slices.iter().map(|s| s.len()).sum();
                    slim_cache_put(
                        cache_key,
                        CachedSlimTexture {
                            unknown1: self.unknown1,
                            typ: self.typ,
                            width: self.width,
                            height: self.height,
                            offset_x: self.offset_x,
                            offset_y: self.offset_y,
                            u: self.u,
                            v: self.v,
                            entry_count: self.entry_count,
                            unknown3: self.unknown3,
                            unknown4: self.unknown4,
                            outlen: self.outlen,
                            slices: decoded_slices.clone(),
                            predecoded: None,
                            approx_bytes,
                        },
                    );
                }
                self.slices = decoded_slices;
                return Ok(());
            }

            bail!("Invalid slim texture container");
        }

        // Legacy slim packs: a bare picture file with no NVSG header at all.
        // Kept so packs written by older tooling still load, but placement fields are lost.
        #[cfg(feature = "image-formats")]
        if buff.len() < 4 || buff[..4] != HZC1_SIGNATURE {
            let img = image::load_from_memory(buff)
                .map_err(|e| anyhow::anyhow!("picture decode failed ({} bytes): {e}", buff.len()))?;
            if !type_callback(TextureType::Single32Bit) {
                bail!("Unexpected picture where a texture was requested");
            }
            self.width = u16::try_from(img.width()).unwrap_or(u16::MAX);
            self.height = u16::try_from(img.height()).unwrap_or(u16::MAX);
            self.typ = TextureType::Single32Bit;
            self.entry_count = 1;
            self.offset_x = 0;
            self.offset_y = 0;
            self.slices.clear();
            self.predecoded = Some(swap_rb(img));
            return Ok(());
        }

        if buff.len() < 4 || buff[..4] != HZC1_SIGNATURE {
            bail!("Invalid HZC1 header");
        }

        if buff.len() < std::mem::size_of::<HZC1HDR>() {
            bail!("buffer too small for HZC1 header");
        }

        let hzc1hdr = HZC1HDR {
            signature: [buff[0], buff[1], buff[2], buff[3]],
            original_length: self.read_u32le(buff, 4)?,
            header_length: self.read_u32le(buff, 8)?,
        };

        let data_len = buff.len() - std::mem::size_of::<HZC1HDR>();
        let data_buff = &buff[std::mem::size_of::<HZC1HDR>()..];

        if data_len < 32 {
            bail!("buffer too small for NVSG header");
        }

        let signature = [data_buff[0], data_buff[1], data_buff[2], data_buff[3]];
        self.unknown1 = self.read_u16le(data_buff, 4)?;

        let typ = self.read_u16le(data_buff, 6)?;
        self.typ = typ.try_into()?;

        self.width = self.read_u16le(data_buff, 8)?;
        self.height = self.read_u16le(data_buff, 10)?;
        self.offset_x = self.read_u16le(data_buff, 12)?;
        self.offset_y = self.read_u16le(data_buff, 14)?;
        self.u = self.read_u16le(data_buff, 16)?;
        self.v = self.read_u16le(data_buff, 18)?;
        self.entry_count = self.read_u32le(data_buff, 20)?;
        self.unknown3 = self.read_u32le(data_buff, 24)?;
        self.unknown4 = self.read_u32le(data_buff, 28)?;

        if signature != NVSG_SIGNATURE {
            bail!("Invalid NVSG header: {:?}", &signature);
        }

        if self.entry_count == 0 {
            self.entry_count = 1;
        }

        #[cfg(target_os = "vita")]
        let data_buff = data_buff.get(hzc1hdr.header_length as usize..)
            .ok_or_else(|| anyhow!("NVSG header exceeds input"))?;
        #[cfg(not(target_os = "vita"))]
        let data_buff = &data_buff[hzc1hdr.header_length as usize..];
        // WMPK: multi-frame texture, one WebP per frame (built by tools/repack_pack.py --frames)
        #[cfg(feature = "image-formats")]
        if data_buff.len() >= 16 && &data_buff[..4] == b"WMPK" {
            let frames = self.read_u32le(data_buff, 4)? as usize;
            let w = self.read_u32le(data_buff, 8)? as usize;
            let h = self.read_u32le(data_buff, 12)? as usize;
            if frames == 0 || w == 0 || h == 0 {
                bail!("Invalid WMPK header");
            }
            let table_end = 16 + frames * 4;
            if data_buff.len() < table_end {
                bail!("WMPK frame table truncated");
            }
            let mut pos = table_end;
            self.typ = TextureType::Multi32Bit;
            self.width = u16::try_from(w).unwrap_or(u16::MAX);
            self.height = u16::try_from(h).unwrap_or(u16::MAX);
            self.entry_count = u32::try_from(frames)?;
            self.slices.clear();
            for i in 0..frames {
                let len = self.read_u32le(data_buff, 16 + i * 4)? as usize;
                if pos + len > data_buff.len() {
                    bail!("WMPK frame out of range");
                }
                let img = image::load_from_memory(&data_buff[pos..pos + len])?;
                pos += len;
                self.slices.push(img.to_rgba8().into_raw());
            }
            self.outlen = Some(w * h * 4 * frames);
            return Ok(());
        }


        #[cfg(feature = "psx")]
        if matches!(self.typ, TextureType::Clut8 | TextureType::Clut4) {
            if !type_callback(self.typ) {
                bail!("Unexpected texture type: {:?}", self.typ);
            }
            return self.read_clut(data_buff);
        }

        let depth = match self.typ {
            TextureType::Single24Bit => 3,
            TextureType::Single32Bit | TextureType::Multi32Bit => 4,
            TextureType::Single8Bit | TextureType::Single1Bit => 1,
            _ => bail!("Invalid NVSG type: {:?}", self.typ),
        };

        if !type_callback(self.typ) {
            bail!("Unexpected texture type: {:?}", self.typ);
        }

        let out_len = hzc1hdr.original_length as usize;

        #[cfg(target_os = "vita")]
        let mut out_buff = vita::inflate(data_buff, out_len)?;

        #[cfg(all(
            not(target_os = "vita"),
            feature = "zlib-flate2",
            not(feature = "no_std")
        ))]
        let mut out_buff = {
            let mut out_buff = vec![0; out_len];
            let mut decoder = ZlibDecoder::new(data_buff);
            decoder.read_exact(&mut out_buff)?;
            out_buff
        };

        #[cfg(all(
            not(target_os = "vita"),
            not(feature = "zlib-flate2"),
            any(feature = "uefi-zlib", feature = "no_std")
        ))]
        let mut out_buff = {
            let decoded = miniz_oxide::inflate::decompress_to_vec_zlib(data_buff)
                .map_err(|e| anyhow!("zlib decompress failed: {e:?}"))?;
            if decoded.len() != out_len {
                bail!(
                    "zlib output length mismatch: expected {}, got {}",
                    out_len,
                    decoded.len()
                );
            }
            decoded
        };

        #[cfg(not(any(feature = "zlib-flate2", feature = "uefi-zlib", feature = "no_std")))]
        compile_error!("Texture decompression requires either zlib-flate2 or uefi-zlib feature");

        if self.typ == TextureType::Single1Bit {
            for byte in &mut out_buff {
                if *byte == 1 {
                    *byte = 0xFF;
                }
            }
        }

        // avoid the re-using issue
        self.slices.clear();
        self.outlen = Some(out_len);
        let frame_len = self.width as u64 * self.height as u64 * depth;

        #[cfg(target_os = "vita")]
        {
            self.packed_frames = None;
            if self.typ == TextureType::Multi32Bit {
                self.packed_frames = Some(out_buff);
                return Ok(());
            }
            // A complete single frame can take ownership without another copy.
            if self.entry_count == 1 && frame_len == out_buff.len() as u64 {
                self.slices.push(out_buff);
                return Ok(());
            }
        }

        for i in 0..self.entry_count as u64 {
            let frame = out_buff
                .get(i as usize * frame_len as usize..(i as usize + 1) * frame_len as usize);

            if let Some(frame) = frame {
                self.slices.push(frame.to_vec());
            }
        }

        Ok(())
    }

    /// A CLUT picture, stored as it is (see rfvp-psx's image.rs): u16 colors, u16 stride, the
    /// palette, then each frame's indices.
    #[cfg(feature = "psx")]
    fn read_clut(&mut self, payload: &[u8]) -> Result<()> {
        let colors = self.read_u16le(payload, 0)? as usize;
        let stride = self.read_u16le(payload, 2)? as usize;
        let palette_end = 4 + colors * 2;
        // Each entry's real alpha follows the palette.
        let alpha_end = palette_end + colors;
        let alpha = payload.get(palette_end..alpha_end).ok_or_else(|| anyhow!("CLUT alpha past the end"))?.to_vec();
        let row = if self.typ == TextureType::Clut4 { stride / 2 } else { stride };
        let frame_len = row * self.height as usize;
        // Each frame as the GPU takes it: colors, stride, palette, its indices.
        self.slices.clear();
        for i in 0..self.entry_count as usize {
            let start = alpha_end + i * frame_len;
            match payload.get(start..start + frame_len) {
                Some(frame) => {
                    let mut bytes = Vec::with_capacity(palette_end + frame_len);
                    bytes.extend_from_slice(&payload[..palette_end]);
                    bytes.extend_from_slice(frame);
                    self.slices.push(bytes);
                }
                None => break,
            }
        }
        self.clut_alpha = alloc::sync::Arc::new(alpha);
        self.clut_stride = stride as u32;
        self.outlen = Some(payload.len());
        Ok(())
    }

    /// A one-frame CLUT file made into its picture in place (the file's bytes become the
    /// picture's: nothing is copied but the alpha table). Returns the file back when it is not
    /// one (another type, several frames), for `read_texture`.
    #[cfg(feature = "psx")]
    pub fn read_single_clut(&mut self, mut buff: Vec<u8>) -> core::result::Result<DynamicImage, Vec<u8>> {
        let field16 = |b: &[u8], at: usize| b.get(at..at + 2).map(|x| u16::from_le_bytes([x[0], x[1]]));
        let field32 = |b: &[u8], at: usize| b.get(at..at + 4).map(|x| u32::from_le_bytes([x[0], x[1], x[2], x[3]]));
        let (Some(header_len), Some(typ), Some(count)) = (field32(&buff, 8), field16(&buff, 18), field32(&buff, 32)) else {
            return Err(buff);
        };
        if buff.get(0..4) != Some(&HZC1_SIGNATURE[..]) || !(typ == 0x10 || typ == 0x11) || count > 1 {
            return Err(buff);
        }
        let h = 12usize;
        self.typ = if typ == 0x11 { TextureType::Clut4 } else { TextureType::Clut8 };
        self.width = field16(&buff, h + 8).unwrap_or(0);
        self.height = field16(&buff, h + 10).unwrap_or(0);
        self.offset_x = field16(&buff, h + 12).unwrap_or(0);
        self.offset_y = field16(&buff, h + 14).unwrap_or(0);
        self.u = field16(&buff, h + 16).unwrap_or(0);
        self.v = field16(&buff, h + 18).unwrap_or(0);
        self.entry_count = 1;
        let start = h + header_len as usize;
        let (Some(colors), Some(stride)) = (field16(&buff, start), field16(&buff, start + 2)) else {
            return Err(buff);
        };
        let (colors, stride) = (colors as usize, stride as usize);
        let palette_end = start + 4 + colors * 2;
        let alpha_end = palette_end + colors;
        let row = if typ == 0x11 { stride / 2 } else { stride };
        let frame_end = alpha_end + row * self.height as usize;
        if buff.len() < frame_end {
            return Err(buff);
        }
        let alpha = buff[palette_end..alpha_end].to_vec();
        buff.truncate(frame_end);
        buff.drain(palette_end..alpha_end);
        buff.drain(..start);
        buff.shrink_to_fit();
        self.clut_alpha = alloc::sync::Arc::new(alpha);
        self.clut_stride = stride as u32;
        Ok(DynamicImage::ImageClut(crate::ClutImage {
            width: self.width as u32,
            height: self.height as u32,
            stride: stride as u32,
            bits: if typ == 0x11 { 4 } else { 8 },
            bytes: buff,
            alpha: self.clut_alpha.clone(),
        }))
    }

    pub fn texture_color_tone_32(
        &mut self,
        index: usize,
        red_value: i32,
        green_value: i32,
        blue_value: i32,
    ) -> Result<()> {
        #[cfg(not(target_os = "vita"))]
        if index >= self.slices.len() {
            bail!("Invalid index: {}", index);
        }

        if self.typ != TextureType::Single32Bit && self.typ != TextureType::Multi32Bit {
            bail!("Invalid texture type: {:?}", self.typ);
        }

        // NVSG 32-bit slices are stored as premultiplied-alpha BGRA.
        // The original engine's color tone operation applies per-channel adjustments and then
        // clamps each channel to alpha to preserve the premultiplied invariant.
        //
        // Script contract for GraphRGB/PartsRGB tone values:
        //   0..=200, where 100 is a no-op.
        #[cfg(target_os = "vita")]
        let texture = self.frame_slice_mut(index)
            .ok_or_else(|| anyhow!("invalid texture frame {}", index))?;
        #[cfg(not(target_os = "vita"))]
        let texture = &mut self.slices[index];

        let r_adj = red_value.clamp(0, 200) as u32;
        let g_adj = green_value.clamp(0, 200) as u32;
        let b_adj = blue_value.clamp(0, 200) as u32;

        // Fast-path: no-op.
        if r_adj == 100 && g_adj == 100 && b_adj == 100 {
            return Ok(());
        }

        #[inline]
        fn apply_one(chan: u8, alpha: u8, adj: u32) -> u8 {
            if adj == 100 {
                return chan;
            }
            let c = chan as u32;
            let a = alpha as u32;
            if adj < 100 {
                // Darken: C = adj * C / 100
                ((adj * c) / 100).min(255) as u8
            } else {
                // Brighten: C = min(A, C + A * (adj - 100) / 255)
                let inc = (a * (adj - 100)) / 255;
                let out = c + inc;
                out.min(a).min(255) as u8
            }
        }

        // Iterate pixels as BGRA.
        let pixel_count = texture.len() / 4;
        for i in 0..pixel_count {
            let base = i * 4;
            let b = texture[base + 0];
            let g = texture[base + 1];
            let r = texture[base + 2];
            let a = texture[base + 3];

            let nb = apply_one(b, a, b_adj).min(a);
            let ng = apply_one(g, a, g_adj).min(a);
            let nr = apply_one(r, a, r_adj).min(a);

            texture[base + 0] = nb;
            texture[base + 1] = ng;
            texture[base + 2] = nr;
            texture[base + 3] = a;
        }

        Ok(())
    }

    #[cfg(not(feature = "no_std"))]
    fn extract_8bit_texture(&self, index: usize, out_path: impl AsRef<Path>) -> Result<()> {
        let slice = &self.slices[index];
        let mut img = GrayAlphaImage::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            let index = (y * self.width as u32 + x) as usize;
            let alpha_value = slice[index];
            *pixel = image::LumaA([0xff, alpha_value]);
        }

        img.save(out_path)?;
        Ok(())
    }

    #[cfg(not(target_os = "vita"))]
    fn as_8bit_texture(&self, index: usize) -> Result<GrayAlphaImage> {
        let slice = &self.slices[index];
        let mut img = GrayAlphaImage::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            #[cfg(feature = "no_std")]
            let mut pixel = pixel;
            let index = (y * self.width as u32 + x) as usize;
            let alpha_value = slice[index];
            *pixel = image::LumaA([0xff, alpha_value]);
        }

        Ok(img)
    }

    #[cfg(target_os = "vita")]
    fn as_8bit_texture(&self, index: usize) -> Result<GrayAlphaImage> {
        let slice = self.frame_bytes(index, 1)?;
        let output_len = slice.len().checked_mul(2)
            .ok_or_else(|| anyhow::anyhow!("alpha image size overflow"))?;
        let mut pixels = Vec::with_capacity(output_len);
        for &alpha in slice {
            pixels.extend_from_slice(&[0xff, alpha]);
        }
        GrayAlphaImage::from_raw(self.width as u32, self.height as u32, pixels)
            .ok_or_else(|| anyhow::anyhow!("invalid alpha image dimensions"))
    }

    #[cfg(not(feature = "no_std"))]
    fn extract_24bit_texture(&self, index: usize, out_path: impl AsRef<Path>) -> Result<()> {
        let slice = &self.slices[index];
        let mut img = ImageBuffer::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            let index = (y * self.width as u32 + x) as usize * 3;
            let r = slice[index + 2];
            let g = slice[index + 1];
            let b = slice[index + 0];
            *pixel = image::Rgb([r, g, b]);
        }

        img.save(out_path)?;
        Ok(())
    }

    #[cfg(not(target_os = "vita"))]
    fn as_24bit_texture(&self, index: usize) -> Result<ImageBuffer<image::Rgb<u8>, Vec<u8>>> {
        let slice = &self.slices[index];
        let mut img = ImageBuffer::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            #[cfg(feature = "no_std")]
            let mut pixel = pixel;
            let index = (y * self.width as u32 + x) as usize * 3;
            let r = slice[index + 2];
            let g = slice[index + 1];
            let b = slice[index + 0];
            *pixel = image::Rgb([r, g, b]);
        }

        Ok(img)
    }

    #[cfg(target_os = "vita")]
    fn as_24bit_texture(&self, index: usize) -> Result<ImageBuffer<image::Rgb<u8>, Vec<u8>>> {
        let mut pixels = self.frame_bytes(index, 3)?.to_vec();
        for pixel in pixels.chunks_exact_mut(3) {
            pixel.swap(0, 2);
        }
        ImageBuffer::from_raw(self.width as u32, self.height as u32, pixels)
            .ok_or_else(|| anyhow::anyhow!("invalid RGB image dimensions"))
    }

    #[cfg(not(target_os = "vita"))]
    fn as_24bit_to_32bit_texture(
        &self,
        index: usize,
    ) -> Result<ImageBuffer<image::Rgba<u8>, Vec<u8>>> {
        let slice = &self.slices[index];
        let mut img = ImageBuffer::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            #[cfg(feature = "no_std")]
            let mut pixel = pixel;
            let index = (y * self.width as u32 + x) as usize * 3;
            let r = slice[index + 2];
            let g = slice[index + 1];
            let b = slice[index + 0];
            *pixel = image::Rgba([r, g, b, 0xff]);
        }

        Ok(img)
    }

    #[cfg(target_os = "vita")]
    fn as_24bit_to_32bit_texture(
        &self,
        index: usize,
    ) -> Result<ImageBuffer<image::Rgba<u8>, Vec<u8>>> {
        let slice = self.frame_bytes(index, 3)?;
        let output_len = (self.width as usize)
            .checked_mul(self.height as usize)
            .and_then(|n| n.checked_mul(4))
            .ok_or_else(|| anyhow::anyhow!("RGBA image size overflow"))?;
        let mut pixels = Vec::with_capacity(output_len);
        // SAFETY: frame_bytes validated 3 bytes per pixel; output_len is the
        // checked 4-byte size. The converter writes all pixels, including tails.
        unsafe {
            rfvp_psv_bgr_to_rgba(slice.as_ptr(), pixels.as_mut_ptr(), output_len / 4);
            pixels.set_len(output_len);
        }
        ImageBuffer::from_raw(self.width as u32, self.height as u32, pixels)
            .ok_or_else(|| anyhow::anyhow!("invalid RGBA image dimensions"))
    }

    #[cfg(not(feature = "no_std"))]
    fn extract_32bit_texture(&self, index: usize, out_path: impl AsRef<Path>) -> Result<()> {
        let slice = &self.slices[index];
        let mut img = ImageBuffer::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            let index = (y * self.width as u32 + x) as usize * 4;
            let r = slice[index + 2];
            let g = slice[index + 1];
            let b = slice[index + 0];
            let a = slice[index + 3];
            *pixel = image::Rgba([r, g, b, a]);
        }

        img.save(out_path)?;
        Ok(())
    }

    #[cfg(not(target_os = "vita"))]
    fn as_32bit_texture(&self, index: usize) -> Result<ImageBuffer<image::Rgba<u8>, Vec<u8>>> {
        let slice = &self.slices[index];
        let mut img = ImageBuffer::new(self.width as u32, self.height as u32);

        for (x, y, pixel) in img.enumerate_pixels_mut() {
            #[cfg(feature = "no_std")]
            let mut pixel = pixel;
            let index = (y * self.width as u32 + x) as usize * 4;
            let r = slice[index + 2];
            let g = slice[index + 1];
            let b = slice[index + 0];
            let a = slice[index + 3];
            *pixel = image::Rgba([r, g, b, a]);
        }

        Ok(img)
    }

    #[cfg(target_os = "vita")]
    fn as_32bit_texture(&self, index: usize) -> Result<ImageBuffer<image::Rgba<u8>, Vec<u8>>> {
        let source = self.frame_bytes(index, 4)?;
        let mut pixels = Vec::with_capacity(source.len());
        // SAFETY: frame_bytes checked the complete source, and the converter
        // initializes every pixel in the separate destination, including tails.
        unsafe {
            rfvp_psv_bgra_to_rgba(source.as_ptr(), pixels.as_mut_ptr(), source.len() / 4);
            pixels.set_len(source.len());
        }
        ImageBuffer::from_raw(self.width as u32, self.height as u32, pixels)
            .ok_or_else(|| anyhow!("invalid RGBA image dimensions"))
    }

    #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
    fn frame_bytes(&self, index: usize, channels: usize) -> Result<&[u8]> {
        let length = (self.width as usize)
            .checked_mul(self.height as usize)
            .and_then(|n| n.checked_mul(channels))
            .ok_or_else(|| anyhow::anyhow!("image size overflow"))?;
        self.frame_slice(index)
            .and_then(|frame| frame.get(..length))
            .ok_or_else(|| anyhow::anyhow!("invalid or truncated texture frame {}", index))
    }

    #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
    fn packed_frame_range(&self, index: usize) -> Option<core::ops::Range<usize>> {
        if self.typ != TextureType::Multi32Bit || index >= self.entry_count as usize {
            return None;
        }
        let stride = (self.width as usize).checked_mul(self.height as usize)?.checked_mul(4)?;
        let start = index.checked_mul(stride)?;
        Some(start..start.checked_add(stride)?)
    }

    #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
    fn frame_slice(&self, index: usize) -> Option<&[u8]> {
        if let Some(pixels) = self.packed_frames.as_ref() {
            pixels.get(self.packed_frame_range(index)?)
        } else {
            self.slices.get(index).map(Vec::as_slice)
        }
    }

    #[cfg(any(target_os = "vita", all(test, feature = "no_std")))]
    fn frame_slice_mut(&mut self, index: usize) -> Option<&mut [u8]> {
        if self.packed_frames.is_some() {
            let range = self.packed_frame_range(index)?;
            self.packed_frames.as_mut()?.get_mut(range)
        } else {
            self.slices.get_mut(index).map(Vec::as_mut_slice)
        }
    }

    #[cfg(not(feature = "no_std"))]
    pub fn extract_textures(&self, output_dir: impl AsRef<Path>) -> Result<()> {
        let output_dir = output_dir.as_ref();
        if !output_dir.exists() {
            std::fs::create_dir(output_dir)?;
        }

        for i in 0..self.entry_count as usize {
            let output = output_dir.join(format!("texture_{}.bmp", i));
            match self.typ {
                TextureType::Single8Bit | TextureType::Single1Bit => {
                    self.extract_8bit_texture(i, output)?
                }
                TextureType::Single24Bit => self.extract_24bit_texture(i, output)?,
                TextureType::Single32Bit | TextureType::Multi32Bit => {
                    self.extract_32bit_texture(i, output)?
                }
                _ => bail!("Invalid texture type: {:?}", self.typ),
            }
        }

        Ok(())
    }

    /// PS1-only derivative; CPU reads continue to return the original Area alpha.
    /// Reuse the input allocation for GPU pixels so loading does not duplicate a full mask.
    #[cfg(feature = "psx")]
    pub fn read_single_ps1_mask(&mut self, mut bytes: Vec<u8>) -> core::result::Result<DynamicImage, Vec<u8>> {
        let (width, height, start, length) = {
            let plane = match crate::ps1_mask::read(&bytes) {
                Ok(Some(plane)) if plane.frames == 1 => plane,
                _ => return Err(bytes),
            };
            let frame = plane.frame(0).unwrap();
            (plane.width, plane.height, frame.as_ptr() as usize - bytes.as_ptr() as usize, frame.len())
        };
        let field16 = |at| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let field32 = |at| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        let expected = usize::from(width) * usize::from(height);
        if field32(4) as usize != expected { return Err(bytes); }
        let compressed = 12 + field32(8) as usize;
        // Exclude the uncompressed GPU trailer and decode into the exact-sized alpha plane.
        let Some(compressed_end) = start.checked_sub(crate::ps1_mask::HEADER_SIZE) else {
            return Err(bytes);
        };
        if compressed > compressed_end { return Err(bytes); }
        let mut alpha = vec![0u8; expected];
        match miniz_oxide::inflate::decompress_slice_iter_to_slice(
            &mut alpha, core::iter::once(&bytes[compressed..compressed_end]), true, false,
        ) {
            Ok(length) if length == expected => {},
            _ => return Err(bytes),
        }
        self.typ = TextureType::Single8Bit;
        self.unknown1 = field16(16);
        self.width = width;
        self.height = height;
        self.offset_x = field16(24);
        self.offset_y = field16(26);
        self.u = field16(28);
        self.v = field16(30);
        self.entry_count = 1;
        self.unknown3 = field32(36);
        self.unknown4 = field32(40);
        self.outlen = Some(expected);
        self.slices.clear();
        bytes.copy_within(start..start + length, 0);
        bytes.truncate(length);
        Ok(DynamicImage::ImagePs1Mask(crate::Ps1MaskImage {
            width: u32::from(width), height: u32::from(height), alpha, gpu: bytes,
        }))
    }

    #[cfg(feature = "psx")]
    pub fn get_ps1_mask_texture(&self, index: usize, bytes: &[u8]) -> Result<DynamicImage> {
        let plane = crate::ps1_mask::read(bytes).map_err(|error| anyhow!(error))?;
        let Some(plane) = plane else {
            log::warn!("PS1 mask {} has no offline Bayer plane; reconvert it for mask dissolves", self.name);
            return self.get_texture(index);
        };
        let alpha = self.slices.get(index).ok_or_else(|| anyhow!("invalid mask frame"))?;
        let gpu = plane.frame(index).ok_or_else(|| anyhow!("invalid mask GPU frame"))?;
        Ok(DynamicImage::ImagePs1Mask(crate::Ps1MaskImage {
            width: u32::from(plane.width), height: u32::from(plane.height),
            alpha: alpha.clone(), gpu: gpu.to_vec(),
        }))
    }

    pub fn get_texture(&self, index: usize) -> Result<DynamicImage> {
        #[cfg(feature = "image-formats")]
        if let Some(img) = self.predecoded.as_ref() {
            return Ok(img.clone());
        }
        #[cfg(target_os = "vita")]
        if self.frame_slice(index).is_none() {
            bail!("Invalid index: {}", index);
        }
        #[cfg(not(target_os = "vita"))]
        if index >= self.slices.len() {
            bail!("Invalid index: {}", index);
        }

        let img = match self.typ {
            #[cfg(feature = "psx")]
            TextureType::Clut8 | TextureType::Clut4 => DynamicImage::ImageClut(crate::ClutImage {
                width: self.width as u32,
                height: self.height as u32,
                stride: self.clut_stride,
                bits: if self.typ == TextureType::Clut4 { 4 } else { 8 },
                bytes: self.slices[index].clone(),
                alpha: self.clut_alpha.clone(),
            }),
            TextureType::Single8Bit | TextureType::Single1Bit => {
                DynamicImage::ImageLumaA8(self.as_8bit_texture(index)?)
            }
            TextureType::Single24Bit => {
                DynamicImage::ImageRgba8(self.as_24bit_to_32bit_texture(index)?)
            }
            TextureType::Single32Bit | TextureType::Multi32Bit => {
                DynamicImage::ImageRgba8(self.as_32bit_texture(index)?)
            }
            _ => bail!("Invalid texture type: {:?}", self.typ),
        };

        Ok(img)
    }
}

/// Slim packs store pixel data with the encoder's channel order (RGBA), while the
/// original NVSG payload is BGR(A). Swap red and blue so both paths agree.
#[cfg(feature = "image-formats")]
fn swap_rb(img: DynamicImage) -> DynamicImage {
    let mut rgba = img.to_rgba8();
    for px in rgba.chunks_exact_mut(4) {
        px.swap(0, 2);
    }
    DynamicImage::ImageRgba8(rgba)
}

#[repr(C, packed)]
#[derive(Default)]
struct HZC1HDR {
    signature: [u8; 4],
    original_length: u32,
    header_length: u32,
}

#[cfg(all(test, not(feature = "no_std")))]
mod tests {
    use super::*;
    use std::path::Path;

    #[test]
    fn test_read_texture() {
        let filepath = Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/testcase/BGS016b"));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();

        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        let output = Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/testcase"));
        container.extract_textures(output).unwrap();
    }

    #[test]
    fn test_read_texture_2() {
        let filepath = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/BGS016a_parts"
        ));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();
        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        let output = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/BGS016a_parts.dir"
        ));
        container.extract_textures(output).unwrap();
    }

    #[test]
    fn test_read_texture_3() {
        let filepath = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/gaiji_shiru156"
        ));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();
        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        assert!(!container.slices.is_empty());

        let output = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/gaiji_shiru156.dir"
        ));
        container.extract_textures(output).unwrap();
    }

    #[test]
    fn test_read_texture_3_2() {
        let filepath = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/gaiji_shiru156"
        ));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();
        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        assert!(!container.slices.is_empty());

        // print all metadata
        crate::trace::vm(format_args!("type: {:?}", container.typ));
        crate::trace::vm(format_args!("width: {}", container.width));
        crate::trace::vm(format_args!("height: {}", container.height));
        crate::trace::vm(format_args!("offset_x: {}", container.offset_x));
        crate::trace::vm(format_args!("offset_y: {}", container.offset_y));
        crate::trace::vm(format_args!("u: {}", container.u));
        crate::trace::vm(format_args!("v: {}", container.v));
        crate::trace::vm(format_args!("entry_count: {}", container.entry_count));
        crate::trace::vm(format_args!("unknown3: {}", container.unknown3));
        crate::trace::vm(format_args!("unknown4: {}", container.unknown4));
    }

    #[test]
    fn test_read_texture_4() {
        let filepath = Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/testcase/sd_302_70"));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();
        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        let output = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/sd_302_70.dir"
        ));
        container.extract_textures(output).unwrap();
    }

    #[test]
    fn test_read_texture_5() {
        let filepath = Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/testcase/sd_302_70"));
        let mut file = std::fs::File::open(filepath).unwrap();
        let mut buffer = Vec::new();
        file.read_to_end(&mut buffer).unwrap();
        let mut container = NvsgTexture::new("");
        container
            .read_texture(&buffer, |typ: TextureType| true)
            .unwrap();
        let output = Path::new(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/testcase/sd_302_70_tone"
        ));

        container.texture_color_tone_32(0, 50, 50, 50).unwrap();
        container.extract_textures(output).unwrap();
    }
}

#[cfg(all(feature = "image-formats", not(feature = "no_std")))]
mod slim_cache {
    use super::{DynamicImage, TextureType};
    use std::collections::VecDeque;
    use std::sync::{Mutex, OnceLock};

    pub(super) const MAX_SLIM_CACHE_BYTES: usize = 128 * 1024 * 1024;
    pub(super) const MAX_SLIM_CACHE_ENTRY_BYTES: usize = 32 * 1024 * 1024;

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    pub(super) struct SlimCacheKey {
        len: usize,
        hash_full: u64,
        hash_ends: u64,
    }

    impl SlimCacheKey {
        pub(super) fn from_bytes(bytes: &[u8]) -> Self {
            let hash_full = fnv1a_64(bytes);
            let mut ends = [0u8; 128];
            let head_len = bytes.len().min(64);
            ends[..head_len].copy_from_slice(&bytes[..head_len]);
            let tail_len = bytes.len().min(64);
            let tail_start = bytes.len() - tail_len;
            ends[64..64 + tail_len].copy_from_slice(&bytes[tail_start..]);
            let hash_ends = fnv1a_64(&ends);
            Self {
                len: bytes.len(),
                hash_full,
                hash_ends,
            }
        }
    }

    fn fnv1a_64(bytes: &[u8]) -> u64 {
        let mut h: u64 = 0xcbf29ce484222325;
        for &b in bytes {
            h ^= b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
        h
    }

    #[derive(Clone)]
    pub(super) struct CachedSlimTexture {
        pub(super) unknown1: u16,
        pub(super) typ: TextureType,
        pub(super) width: u16,
        pub(super) height: u16,
        pub(super) offset_x: u16,
        pub(super) offset_y: u16,
        pub(super) u: u16,
        pub(super) v: u16,
        pub(super) entry_count: u32,
        pub(super) unknown3: u32,
        pub(super) unknown4: u32,
        pub(super) outlen: Option<usize>,
        pub(super) slices: Vec<Vec<u8>>,
        pub(super) predecoded: Option<DynamicImage>,
        pub(super) approx_bytes: usize,
    }

    #[derive(Default)]
    struct SlimTextureCache {
        entries: VecDeque<(SlimCacheKey, CachedSlimTexture)>,
        total_bytes: usize,
    }

    fn cache() -> &'static Mutex<SlimTextureCache> {
        static CACHE: OnceLock<Mutex<SlimTextureCache>> = OnceLock::new();
        CACHE.get_or_init(|| Mutex::new(SlimTextureCache::default()))
    }

    pub(super) fn get(key: SlimCacheKey) -> Option<CachedSlimTexture> {
        let mut guard = cache().lock().ok()?;
        let pos = guard.entries.iter().position(|(k, _)| *k == key)?;
        let entry = guard.entries.remove(pos)?;
        let cloned = entry.1.clone();
        guard.entries.push_back(entry);
        Some(cloned)
    }

    pub(super) fn put(key: SlimCacheKey, value: CachedSlimTexture) {
        if value.approx_bytes > MAX_SLIM_CACHE_ENTRY_BYTES {
            return;
        }
        let Ok(mut guard) = cache().lock() else {
            return;
        };
        if let Some(pos) = guard.entries.iter().position(|(k, _)| *k == key) {
            if let Some((_, old)) = guard.entries.remove(pos) {
                guard.total_bytes = guard.total_bytes.saturating_sub(old.approx_bytes);
            }
        }
        while guard.total_bytes.saturating_add(value.approx_bytes) > MAX_SLIM_CACHE_BYTES {
            let Some((_, evicted)) = guard.entries.pop_front() else {
                break;
            };
            guard.total_bytes = guard.total_bytes.saturating_sub(evicted.approx_bytes);
        }
        guard.total_bytes = guard.total_bytes.saturating_add(value.approx_bytes);
        guard.entries.push_back((key, value));
    }
}

#[cfg(all(feature = "image-formats", not(feature = "no_std")))]
use slim_cache::{
    get as slim_cache_get, put as slim_cache_put, CachedSlimTexture, SlimCacheKey,
};
