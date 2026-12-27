//! A minimal adb client for a phone to drive its own adbd: pairing with a wireless debugging code,
//! then shell commands over the TLS connection or the classic port.

mod spake2;

use eyre::{Result, WrapErr, ensure, eyre};
use openssl::asn1::Asn1Time;
use openssl::bn::{BigNum, BigNumContext};
use openssl::hash::MessageDigest;
use openssl::pkey::{Id, PKey, Private};
use openssl::pkey_ctx::PkeyCtx;
use openssl::rsa::Rsa;
use openssl::ssl::{SslConnector, SslMethod, SslStream, SslVerifyMode, SslVersion};
use openssl::symm::{Cipher, decrypt_aead, encrypt_aead};
use openssl::x509::{X509, X509NameBuilder};
use std::io::{Read, Write};
use std::net::TcpStream;
use std::path::Path;
use std::time::Duration;

const TIMEOUT: Duration = Duration::from_secs(10);

/// The RSA key adbd knows Slipstream by, kept as PEM.
pub struct Key(PKey<Private>);

impl Key {
    /// Made and saved at [path] the first time.
    pub fn load_or_create(path: &Path) -> Result<Self> {
        if let Ok(pem) = std::fs::read(path) {
            return Ok(Self(PKey::private_key_from_pem(&pem)?));
        }
        let key = PKey::from_rsa(Rsa::generate(2048)?)?;
        let tmp = path.with_extension("tmp");
        std::fs::write(&tmp, key.private_key_to_pem_pkcs8()?)?;
        std::fs::rename(&tmp, path)?;
        Ok(Self(key))
    }

    fn certificate(&self) -> Result<X509> {
        let mut name = X509NameBuilder::new()?;
        name.append_entry_by_text("CN", "Slipstream")?;
        let name = name.build();
        let mut cert = X509::builder()?;
        cert.set_version(2)?;
        let serial = BigNum::from_u32(1)?.to_asn1_integer()?;
        cert.set_serial_number(&serial)?;
        cert.set_subject_name(&name)?;
        cert.set_issuer_name(&name)?;
        cert.set_pubkey(&self.0)?;
        cert.set_not_before(&*Asn1Time::days_from_now(0)?)?;
        cert.set_not_after(&*Asn1Time::days_from_now(3650)?)?;
        cert.sign(&self.0, MessageDigest::sha256())?;
        Ok(cert.build())
    }

    /// android_pubkey's encoding, base64, then a name: the line adbd keeps in adb_keys.
    fn adb_public(&self, name: &str) -> Result<Vec<u8>> {
        const WORDS: usize = 64;
        let rsa = self.0.rsa()?;
        let n = rsa.n();
        let mut ctx = BigNumContext::new()?;
        let one = BigNum::from_u32(1)?;
        let mut r32 = BigNum::new()?;
        r32.lshift(&one, 32)?;
        let mut n0 = BigNum::new()?;
        n0.nnmod(n, &r32, &mut ctx)?;
        let mut inv = BigNum::new()?;
        inv.mod_inverse(&n0, &r32, &mut ctx)?;
        let mut n0inv = BigNum::new()?;
        n0inv.checked_sub(&r32, &inv)?;
        let mut r = BigNum::new()?;
        r.lshift(&one, (WORDS * 32) as i32)?;
        let mut rr = BigNum::new()?;
        rr.mod_sqr(&r, n, &mut ctx)?;

        let mut out = Vec::with_capacity(8 + WORDS * 8 + 4);
        out.extend((WORDS as u32).to_le_bytes());
        out.extend(le_u32(&n0inv, 1).iter());
        out.extend(le_u32(n, WORDS));
        out.extend(le_u32(&rr, WORDS));
        out.extend(le_u32(rsa.e(), 1));
        let mut line = openssl::base64::encode_block(&out).into_bytes();
        line.extend(format!(" {name}\0").as_bytes());
        Ok(line)
    }

    fn tls(&self) -> Result<SslConnector> {
        let mut builder = SslConnector::builder(SslMethod::tls_client())?;
        builder.set_min_proto_version(Some(SslVersion::TLS1_3))?;
        builder.set_verify(SslVerifyMode::NONE);
        let cert = self.certificate()?;
        builder.set_certificate(&cert)?;
        builder.set_private_key(&self.0)?;
        Ok(builder.build())
    }

    fn handshake(&self, socket: TcpStream) -> Result<SslStream<TcpStream>> {
        let ssl = self.tls()?.configure()?.verify_hostname(false).use_server_name_indication(false);
        ssl.connect("adb", socket).map_err(|e| eyre!("TLS handshake: {e}"))
    }
}

/// [n] as [words] little-endian 32-bit words.
fn le_u32(n: &openssl::bn::BigNumRef, words: usize) -> Vec<u8> {
    let mut bytes = n.to_vec();
    bytes.reverse();
    bytes.resize(words * 4, 0);
    bytes
}

fn connect(host: &str, port: u16) -> Result<TcpStream> {
    let socket = TcpStream::connect((host, port)).wrap_err_with(|| format!("connecting to {host}:{port}"))?;
    socket.set_nodelay(true)?;
    socket.set_read_timeout(Some(TIMEOUT))?;
    socket.set_write_timeout(Some(TIMEOUT))?;
    Ok(socket)
}

/// Pairs [key] with the adbd showing [code], at its pairing port.
pub fn pair(key: &Key, host: &str, port: u16, code: &str, name: &str) -> Result<()> {
    const HEADER_VERSION: u8 = 1;
    const SPAKE2_MSG: u8 = 0;
    const PEER_INFO: u8 = 1;
    const PEER_INFO_SIZE: usize = 8192;

    let mut tls = key.handshake(connect(host, port)?)?;
    let mut password = code.as_bytes().to_vec();
    let mut exported = [0u8; 64];
    tls.ssl().export_keying_material(&mut exported, "adb-label\0", None)?;
    password.extend(exported);

    let spake = spake2::Spake2::new(spake2::Role::Alice, b"adb pair client\0", b"adb pair server\0", &password)?;
    let write = |tls: &mut SslStream<TcpStream>, kind: u8, payload: &[u8]| -> Result<()> {
        let mut packet = vec![HEADER_VERSION, kind];
        packet.extend((payload.len() as u32).to_be_bytes());
        packet.extend(payload);
        tls.write_all(&packet)?;
        Ok(())
    };
    let read = |tls: &mut SslStream<TcpStream>, kind: u8| -> Result<Vec<u8>> {
        let mut header = [0u8; 6];
        tls.read_exact(&mut header).wrap_err("pairing closed: wrong code?")?;
        let size = u32::from_be_bytes(header[2..6].try_into().unwrap()) as usize;
        ensure!(header[0] == HEADER_VERSION && header[1] == kind, "unexpected pairing packet {header:?}");
        ensure!(size <= PEER_INFO_SIZE * 2, "pairing packet of {size} bytes");
        let mut payload = vec![0u8; size];
        tls.read_exact(&mut payload)?;
        Ok(payload)
    };

    write(&mut tls, SPAKE2_MSG, spake.msg())?;
    let theirs = read(&mut tls, SPAKE2_MSG)?;
    let shared = spake.process(&theirs)?;

    let mut aes_key = [0u8; 16];
    let mut hkdf = PkeyCtx::new_id(Id::HKDF)?;
    hkdf.derive_init()?;
    hkdf.set_hkdf_md(openssl::md::Md::sha256())?;
    hkdf.set_hkdf_key(&shared)?;
    hkdf.add_hkdf_info(b"adb pairing_auth aes-128-gcm key")?;
    hkdf.derive(Some(&mut aes_key))?;
    // The nonce is each direction's message count, little-endian.
    let nonce = |sequence: u64| {
        let mut n = [0u8; 12];
        n[..8].copy_from_slice(&sequence.to_le_bytes());
        n
    };

    let mut info = vec![0u8; PEER_INFO_SIZE];
    let public = key.adb_public(name)?;
    info[1..1 + public.len().min(PEER_INFO_SIZE - 1)].copy_from_slice(&public[..public.len().min(PEER_INFO_SIZE - 1)]);
    let mut tag = [0u8; 16];
    let mut sealed = encrypt_aead(Cipher::aes_128_gcm(), &aes_key, Some(&nonce(0)), &[], &info, &mut tag)?;
    sealed.extend(tag);
    write(&mut tls, PEER_INFO, &sealed)?;

    let theirs = read(&mut tls, PEER_INFO)?;
    ensure!(theirs.len() > 16, "short peer info");
    let (body, tag) = theirs.split_at(theirs.len() - 16);
    decrypt_aead(Cipher::aes_128_gcm(), &aes_key, Some(&nonce(0)), &[], body, tag)
        .map_err(|_| eyre!("wrong pairing code"))?;
    Ok(())
}

const A_CNXN: u32 = 0x4e584e43;
const A_OPEN: u32 = 0x4e45504f;
const A_OKAY: u32 = 0x59414b4f;
const A_CLSE: u32 = 0x45534c43;
const A_WRTE: u32 = 0x45545257;
const A_STLS: u32 = 0x534c5453;
const A_AUTH: u32 = 0x48545541;
const VERSION: u32 = 0x01000001;
const MAX_DATA: u32 = 1024 * 1024;

struct Message {
    command: u32,
    arg0: u32,
    arg1: u32,
    data: Vec<u8>,
}

fn send(out: &mut impl Write, command: u32, arg0: u32, arg1: u32, data: &[u8]) -> Result<()> {
    let mut packet = Vec::with_capacity(24 + data.len());
    for word in [command, arg0, arg1, data.len() as u32, 0, command ^ 0xffff_ffff] {
        packet.extend(word.to_le_bytes());
    }
    packet.extend(data);
    out.write_all(&packet)?;
    out.flush()?;
    Ok(())
}

fn receive(input: &mut impl Read) -> Result<Message> {
    let mut header = [0u8; 24];
    input.read_exact(&mut header)?;
    let word = |i: usize| u32::from_le_bytes(header[i * 4..i * 4 + 4].try_into().unwrap());
    ensure!(word(5) == word(0) ^ 0xffff_ffff, "bad adb message magic");
    ensure!(word(3) <= MAX_DATA, "adb message of {} bytes", word(3));
    let mut data = vec![0u8; word(3) as usize];
    input.read_exact(&mut data)?;
    Ok(Message { command: word(0), arg0: word(1), arg1: word(2), data })
}

trait Stream: Read + Write {}
impl<T: Read + Write> Stream for T {}

const AUTH_TOKEN: u32 = 1;
const AUTH_SIGNATURE: u32 = 2;
/// SHA-1's DigestInfo prefix: adbd's token stands in for the digest.
const SHA1_PREFIX: [u8; 15] = [0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14];

/// A connection to adbd: TLS at a wireless debugging port, RSA auth at the classic one.
fn open(key: &Key, host: &str, port: u16) -> Result<Box<dyn Stream>> {
    let mut plain = connect(host, port)?;
    send(&mut plain, A_CNXN, VERSION, MAX_DATA, b"host::\0")?;
    let reply = receive(&mut plain)?;
    match reply.command {
        A_STLS => {
            send(&mut plain, A_STLS, 0x01000000, 0, &[])?;
            // TLS 1.3 refuses an unknown client certificate after the handshake, at the first read.
            let mut tls = key.handshake(plain).wrap_err("not paired")?;
            let reply = receive(&mut tls).wrap_err("not paired")?;
            ensure!(reply.command == A_CNXN, "adbd refused the connection");
            Ok(Box::new(tls))
        }
        A_AUTH => {
            ensure!(reply.arg0 == AUTH_TOKEN, "unexpected adb auth {}", reply.arg0);
            let mut digest = SHA1_PREFIX.to_vec();
            digest.extend(&reply.data);
            let rsa = key.0.rsa()?;
            let mut signature = vec![0u8; rsa.size() as usize];
            let len = rsa.private_encrypt(&digest, &mut signature, openssl::rsa::Padding::PKCS1)?;
            send(&mut plain, A_AUTH, AUTH_SIGNATURE, 0, &signature[..len])?;
            // Offering the public key instead would ask on the phone's screen.
            let reply = receive(&mut plain)?;
            ensure!(reply.command == A_CNXN, "not paired");
            Ok(Box::new(plain))
        }
        // adbd without auth (ro.adb.secure=0), as on emulators.
        A_CNXN => Ok(Box::new(plain)),
        other => Err(eyre!("unexpected adb reply {other:#x}")),
    }
}

const LOCAL: u32 = 1;

/// Runs [command] through adbd's shell, returning what it printed.
pub fn shell(key: &Key, host: &str, port: u16, command: &str) -> Result<String> {
    let mut adb = open(key, host, port)?;
    send(&mut adb, A_OPEN, LOCAL, 0, format!("shell:{command}\0").as_bytes())?;
    let mut output = Vec::new();
    loop {
        let message = receive(&mut adb)?;
        match message.command {
            A_OKAY => {}
            A_WRTE => {
                output.extend(&message.data);
                send(&mut adb, A_OKAY, LOCAL, message.arg0, &[])?;
            }
            A_CLSE => {
                let _ = send(&mut adb, A_CLSE, LOCAL, message.arg0, &[]);
                break;
            }
            other => return Err(eyre!("unexpected adb message {other:#x} ({}, {})", message.arg0, message.arg1)),
        }
    }
    Ok(String::from_utf8_lossy(&output).into_owned())
}

/// Has adbd restart listening on the classic [tcp_port] as well, which takes its children with it.
pub fn tcpip(key: &Key, host: &str, port: u16, tcp_port: u16) -> Result<()> {
    let mut adb = open(key, host, port)?;
    send(&mut adb, A_OPEN, LOCAL, 0, format!("tcpip:{tcp_port}\0").as_bytes())?;
    // adbd drops the connection as it restarts.
    while let Ok(message) = receive(&mut adb) {
        match message.command {
            A_WRTE => {
                let _ = send(&mut adb, A_OKAY, LOCAL, message.arg0, &[]);
            }
            A_CLSE => break,
            _ => {}
        }
    }
    Ok(())
}
