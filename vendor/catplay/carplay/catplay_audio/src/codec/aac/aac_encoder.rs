//! AAC-LC and AAC-ELD encoder on top of the FDK library that already backs the decoder.
//!
//! Uses `fdk-aac-sys` directly to set buffer sizes in bytes and the ELD granule length.

use std::{ffi::c_void, mem, ptr};

use fdk_aac_sys as sys;

use crate::{
    AudioCodec, AudioStreamBasicDescription,
    codec::{AudioEncoder, AudioEncoderFactory},
};

use super::AacError;

/// Raw AAC encoder: each `encode` takes exactly one packet of interleaved PCM16
/// and writes exactly one access unit.
pub struct AacEncoder {
    handle: sys::HANDLE_AACENCODER,
    input: AudioStreamBasicDescription,
    output: AudioStreamBasicDescription,
    packet_samples: usize,
}

// SAFETY: the handle is owned by this value and only used through `&mut self`.
unsafe impl Send for AacEncoder {}

impl Drop for AacEncoder {
    fn drop(&mut self) {
        // SAFETY: the handle came from `aacEncOpen` and is closed once.
        unsafe { sys::aacEncClose(&mut self.handle) };
    }
}

fn check(result: sys::AACENC_ERROR) -> Result<(), AacError> {
    if result == sys::AACENC_ERROR_AACENC_OK {
        Ok(())
    } else {
        Err(AacError::Encoder(result as u32))
    }
}

impl AudioEncoderFactory for AacEncoder {
    type Error = AacError;

    fn new(input: AudioStreamBasicDescription, output: AudioStreamBasicDescription) -> Result<Self, Self::Error> {
        let eld = match output.format {
            AudioCodec::Mpeg4Aac => false,
            AudioCodec::Mpeg4AacEld => true,
            _ => return Err(AacError::Unknown),
        };
        let channels = output.channels();
        if input.format != AudioCodec::LinearPcm
            || input.bits_per_channel != 16
            || input.sample_rate != output.sample_rate
            || input.channels() != channels
            || !(channels == 1 || channels == 2)
        {
            return Err(AacError::Unknown);
        }

        let mut handle = ptr::null_mut();
        // SAFETY: `handle` is a valid out pointer.
        check(unsafe { sys::aacEncOpen(&mut handle, 0, u32::from(channels)) })?;
        // Constructed first, so that any error below closes the handle.
        let mut encoder = Self {
            handle,
            input,
            output,
            packet_samples: output.frames_per_packet as usize * usize::from(channels),
        };

        let aot = if eld {
            sys::AUDIO_OBJECT_TYPE_AOT_ER_AAC_ELD
        } else {
            sys::AUDIO_OBJECT_TYPE_AOT_AAC_LC
        };
        encoder.set(sys::AACENC_PARAM_AACENC_AOT, aot as u32)?;
        encoder.set(sys::AACENC_PARAM_AACENC_SAMPLERATE, output.sample_rate)?;
        encoder.set(sys::AACENC_PARAM_AACENC_CHANNELMODE, u32::from(channels))?;
        encoder.set(sys::AACENC_PARAM_AACENC_BITRATEMODE, 0)?;
        encoder.set(sys::AACENC_PARAM_AACENC_BITRATE, 64_000 * u32::from(channels))?;
        encoder.set(sys::AACENC_PARAM_AACENC_TRANSMUX, 0)?;
        if eld {
            encoder.set(sys::AACENC_PARAM_AACENC_SBR_MODE, 0)?;
            encoder.set(sys::AACENC_PARAM_AACENC_GRANULE_LENGTH, output.frames_per_packet)?;
        }
        // SAFETY: all-null arguments initialise the encoder, as FDK documents.
        check(unsafe { sys::aacEncEncode(encoder.handle, ptr::null(), ptr::null(), ptr::null(), ptr::null_mut()) })?;

        // SAFETY: zero is a valid value for this plain C struct, which FDK then fills.
        let mut info: sys::AACENC_InfoStruct = unsafe { mem::zeroed() };
        check(unsafe { sys::aacEncInfo(encoder.handle, &mut info) })?;
        if info.frameLength != output.frames_per_packet {
            return Err(AacError::Unknown);
        }

        // Prime with silence, so that the first real packet already yields an access unit.
        let silence = vec![0i16; encoder.packet_samples];
        let mut scratch = vec![0u8; info.maxOutBufBytes as usize];
        for _ in 0..8 {
            if encoder.encode_packet(&silence, &mut scratch)?.0 > 0 {
                return Ok(encoder);
            }
        }
        Err(AacError::Unknown)
    }
}

impl AacEncoder {
    fn set(&mut self, param: sys::AACENC_PARAM, value: u32) -> Result<(), AacError> {
        // SAFETY: the handle is open.
        check(unsafe { sys::aacEncoder_SetParam(self.handle, param, value) })
    }

    fn encode_packet(&mut self, samples: &[i16], output: &mut [u8]) -> Result<(usize, usize), AacError> {
        let mut in_ptr = samples.as_ptr() as *mut c_void;
        let mut in_id = sys::AACENC_BufferIdentifier_IN_AUDIO_DATA as i32;
        let mut in_bytes = mem::size_of_val(samples) as i32;
        let mut in_element = mem::size_of::<i16>() as i32;
        let in_desc = sys::AACENC_BufDesc {
            numBufs: 1,
            bufs: &mut in_ptr,
            bufferIdentifiers: &mut in_id,
            bufSizes: &mut in_bytes,
            bufElSizes: &mut in_element,
        };

        let mut out_ptr = output.as_mut_ptr().cast::<c_void>();
        let mut out_id = sys::AACENC_BufferIdentifier_OUT_BITSTREAM_DATA as i32;
        let mut out_bytes = output.len() as i32;
        let mut out_element = 1;
        let out_desc = sys::AACENC_BufDesc {
            numBufs: 1,
            bufs: &mut out_ptr,
            bufferIdentifiers: &mut out_id,
            bufSizes: &mut out_bytes,
            bufElSizes: &mut out_element,
        };

        let in_args = sys::AACENC_InArgs {
            numInSamples: samples.len() as i32,
            numAncBytes: 0,
        };
        // SAFETY: plain C struct, filled by the call.
        let mut out_args: sys::AACENC_OutArgs = unsafe { mem::zeroed() };
        // SAFETY: the descriptors point at live buffers of the stated sizes.
        check(unsafe { sys::aacEncEncode(self.handle, &in_desc, &out_desc, &in_args, &mut out_args) })?;
        Ok((out_args.numOutBytes as usize, out_args.numInSamples as usize))
    }
}

impl AudioEncoder for AacEncoder {
    type Error = AacError;
    type Sample = i16;

    fn input_type(&self) -> AudioStreamBasicDescription {
        self.input
    }

    fn output_type(&self) -> AudioStreamBasicDescription {
        self.output
    }

    fn encode(&mut self, samples: &[i16], output: &mut [u8]) -> Result<(usize, usize), Self::Error> {
        if samples.len() != self.packet_samples {
            return Err(AacError::Unknown);
        }
        let (written, consumed) = self.encode_packet(samples, output)?;
        if written == 0 || consumed != samples.len() {
            return Err(AacError::Unknown);
        }
        Ok((written, consumed))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::codec::{AudioDecoder, AudioDecoderFactory, aac::AacDecoder, runtime::AudioEncoderDispatch};

    /// Encode a tone through the runtime dispatch, as the RTP sender does, and decode it back.
    fn round_trip(output: AudioStreamBasicDescription) {
        let channels = output.channels();
        let input = AudioStreamBasicDescription::fill_pcm(output.sample_rate, 16, 16, channels, false);
        let mut encoder = AudioEncoderDispatch::new(input, output).expect("encoder");
        let mut decoder = AacDecoder::new(output).expect("decoder");
        let frames = output.frames_per_packet as usize;
        // The size of the payload area in an RTP packet is below 1500 bytes.
        let mut packet = [0u8; 1400];
        let mut pcm = vec![0i16; 8192];
        let mut peak = 0;
        for n in 0..50 {
            let samples: Vec<i16> = (0..frames)
                .flat_map(|i| {
                    let t = (n * frames + i) as f32 / output.sample_rate as f32;
                    let v = ((t * 440.0 * std::f32::consts::TAU).sin() * 10_000.0) as i16;
                    std::iter::repeat_n(v, usize::from(channels))
                })
                .collect();
            let (written, consumed) = encoder.encode(&samples, &mut packet).expect("encode");
            assert!(written > 0);
            assert_eq!(consumed, samples.len());
            let (decoded, _) = decoder.decode(&packet[..written], &mut pcm).expect("decode");
            assert_eq!(decoded, samples.len());
            if n > 10 {
                peak = pcm[..decoded].iter().map(|v| v.unsigned_abs()).max().unwrap().max(peak);
            }
        }
        assert!((8_000..13_000).contains(&peak), "peak {peak}");
    }

    #[test]
    fn aac_lc_round_trip() {
        round_trip(AudioStreamBasicDescription::fill_aac_lc(44_100, 2));
        round_trip(AudioStreamBasicDescription::fill_aac_lc(48_000, 2));
    }

    #[test]
    fn aac_eld_round_trip() {
        round_trip(AudioStreamBasicDescription::fill_aac_eld(44_100, 2));
        round_trip(AudioStreamBasicDescription::fill_aac_eld(16_000, 1));
    }
}
