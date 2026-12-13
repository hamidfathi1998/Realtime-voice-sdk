# Reference speech

`hello.pcm` contains four repetitions of the spoken English word “hello”, recorded by **Dvortygirl** on
13 August 2005 and released worldwide into the **public domain (PD-self)**:

- Source and license: https://commons.wikimedia.org/wiki/File:En-us-hello.ogg
- Source bytes: https://upload.wikimedia.org/wikipedia/commons/5/52/En-us-hello.ogg
- Source SHA-256: `ade8485f1cfd454e27ec1bb93cc0234d3187b2507230f72e96f46ac686e82972`
- Single-word PCM SHA-256: `c0185858e75d5d8076d03ef390cd210a78a54657ef04870af3d213f0156781bd`
- Bundled clip SHA-256: `77fad4d84c00621363d7f5c3281a15d28cbc842fa449a91d481f0a331a5fbb40`
- Convert: `ffmpeg -i En-us-hello.ogg -ar 16000 -ac 1 -f s16le hello-word.pcm`.
- Repeat four times with 250 ms silence between words:
  `python3 -c "from pathlib import Path; w=Path('hello-word.pcm').read_bytes(); Path('hello.pcm').write_bytes((w+bytes(8000))*3+w)"`.
- 86,416 bytes, 43,208 mono PCM16 samples, 2.7005 seconds, little endian, no header.

Repetition makes the reference long enough to exercise Interrupt manually. It does
not add any synthesized speech or imply that the server recognized a spoken request.

The fixture is bundled for a repeatable speech playback check. It is not generated
ASR, a synthesized response to the speaker, or an audio quality benchmark. Personal
echo recordings remain in bounded memory and are never written as fixtures.
