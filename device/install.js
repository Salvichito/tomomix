// Puts Tomomix on a board over USB. Like install.sh, it writes four separate parts and never clears the
// whole chip, so the pet stays through updates and other projects' saves aren't touched.
import { ESPError, ESPLoader, Transport } from "./esptool.js";
import HELPER from "./helper.js";

const PARTS = [[0x0, "bootloader.bin"], [0x8000, "partition-table.bin"], [0x10000, "tomomix.bin"], [0x310000, "art.bin"]];
const FLASH = 0x1000000;
const PIECE = 0x80000;
const SPEED = 921600;

const $ = (id) => document.getElementById(id);
const board = () => document.querySelector("[name=board]:checked")?.value;
let busy = false;

class Stop extends Error {}

// esptool-js 0.7.1 asks an ESP32-S3 for its revision at the older ESP32's address, which crashes the chip.
// Nothing here needs the revision.
class Loader extends ESPLoader {
  async detectChip(...how) {
    await super.detectChip(...how);
    this.chip.getChipRevision = undefined;
    await this.stopWatchdogs();
    await this.letGoOfPower();
  }
  // Over USB the chip's two watchdogs keep running and would restart the board in the middle of the work. These are
  // the steps of the esptool program, which esptool-js leaves out for this chip.
  async stopWatchdogs() {
    await this.writeReg(0x600080b0, 0x50d83aa1); // unlock, off, lock
    await this.writeReg(0x60008098, 0);
    await this.writeReg(0x600080b0, 0);
    await this.writeReg(0x600080b8, 0x8f1d312a); // unlock, let it feed itself, lock
    await this.writeReg(0x600080b4, ((await this.readReg(0x600080b4)) | 0x80000000) >>> 0);
    await this.writeReg(0x600080b8, 0);
  }
  // Tomomix has the 1.54" hold its own battery power on, also through a restart. Held during this work, a board that
  // got stuck would stay on after unplugging it, with a dark screen and no way to reach it. Tomomix takes hold again
  // when it starts; the 2.16" doesn't use this pin for its power.
  async letGoOfPower() {
    await this.writeReg(0x600080d8, 0, 1 << 2);
  }
  // esptool-js brings a newer helper program than install.sh uses. It installs fine, but a real 1.54" board went quiet as
  // soon as its memory was read with it, so copies are made with the one that install.sh uses.
  async runStub() {
    if (!this.forReading) return super.runStub();
    const bytes = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0));
    for (const [data, address] of [[bytes(HELPER.text), HELPER.text_start], [bytes(HELPER.data), HELPER.data_start]]) {
      const size = this.ESP_RAM_BLOCK, blocks = Math.ceil(data.length / size);
      await this.memBegin(data.length, blocks, size, address);
      for (let i = 0; i < blocks; i++) await this.memBlock(data.slice(i * size, (i + 1) * size), i);
    }
    await this.memFinish(HELPER.entry);
    const answer = String.fromCharCode(...(await this.transport.read(this.DEFAULT_TIMEOUT)));
    if (answer !== "OHAI") throw new ESPError(`The helper program didn't start: ${answer}`);
    this.IS_STUB = true;
    return this.chip;
  }
  // Or the board could come back waiting for an install instead of starting
  async startNormally() {
    await this.writeReg(0x6000812c, 0, 1);
  }
}

// esptool-js looks for new data on a timer, and a browser slows timers to one a second while its window is
// hidden or covered: a copy would take hours. This one goes on as soon as data comes in.
class Port extends Transport {
  constructor(device) {
    super(device, false);
    let waiting = this.buffer;
    Object.defineProperty(this, "buffer", {
      get: () => waiting,
      set: (bytes) => {
        waiting = bytes;
        if (bytes.length) this.arrived?.();
      },
    });
  }
  async read(timeout) {
    const packet = [];
    let started = false, escaping = false;
    for (;;) {
      if (!this.buffer.length)
        await new Promise((done, failed) => {
          const timer = setTimeout(() => failed(new ESPError("The board went quiet")), timeout);
          this.arrived = () => { clearTimeout(timer); done(); };
        }).finally(() => (this.arrived = null));
      const bytes = this.buffer;
      this.flushInput();
      for (let i = 0; i < bytes.length; i++) {
        const byte = bytes[i];
        if (!started) {
          if (byte !== 0xc0) throw new ESPError("Unexpected data from the board");
          started = true;
        } else if (byte === 0xc0) {
          this.buffer = bytes.slice(i + 1);
          return Uint8Array.from(packet);
        } else if (escaping) {
          packet.push(byte === 0xdc ? 0xc0 : 0xdb);
          escaping = false;
        } else if (byte === 0xdb) escaping = true;
        else packet.push(byte);
      }
    }
  }
}

function say(text, kind = "") {
  $("work").hidden = false;
  $("status").textContent = text;
  $("status").className = kind;
}
function progress(share) {
  if (share === null) $("bar").removeAttribute("value");
  else $("bar").value = share;
  $("percent").textContent = share ? `${Math.floor(share * 100)}%` : "";
}
function refresh() {
  $("install").disabled = busy || !board() || !navigator.serial;
  $("choose").disabled = busy;
  $("restore").disabled = busy || !navigator.serial;
  $("pick").hidden = !!board() || busy;
  for (const input of document.querySelectorAll("#installer input")) input.disabled = busy;
}

function md5(bytes) {
  const words = new Uint32Array((((bytes.length + 8) >> 6) + 1) * 16);
  new Uint8Array(words.buffer).set(bytes);
  new Uint8Array(words.buffer)[bytes.length] = 0x80;
  words[words.length - 2] = bytes.length * 8;
  words[words.length - 1] = Math.floor(bytes.length / 0x20000000);
  let [a0, b0, c0, d0] = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476];
  for (let at = 0; at < words.length; at += 16) {
    let [a, b, c, d] = [a0, b0, c0, d0];
    for (let i = 0; i < 64; i++) {
      let f, g;
      if (i < 16) [f, g] = [(b & c) | (~b & d), i];
      else if (i < 32) [f, g] = [(d & b) | (~d & c), (5 * i + 1) & 15];
      else if (i < 48) [f, g] = [b ^ c ^ d, (3 * i + 5) & 15];
      else [f, g] = [c ^ (b | ~d), (7 * i) & 15];
      const sum = (a + f + SINES[i] + words[at + g]) | 0, turn = TURNS[(i >> 4) * 4 + (i & 3)];
      [a, d, c, b] = [d, c, b, (b + ((sum << turn) | (sum >>> (32 - turn)))) | 0];
    }
    a0 = (a0 + a) | 0; b0 = (b0 + b) | 0; c0 = (c0 + c) | 0; d0 = (d0 + d) | 0;
  }
  return [...new Uint8Array(new Int32Array([a0, b0, c0, d0]).buffer)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
const TURNS = [7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21];
const SINES = Array.from({ length: 64 }, (_, i) => Math.floor(Math.abs(Math.sin(i + 1)) * 2 ** 32));

async function download(which) {
  return Promise.all(PARTS.map(async ([address, name]) => {
    const answer = await fetch(`firmware/${which}/${name}`, { cache: "no-cache" }).catch(() => null);
    if (!answer?.ok) throw new Stop("Tomomix couldn't be downloaded. Check your internet connection and try again. Nothing was changed.");
    return { address, data: new Uint8Array(await answer.arrayBuffer()) };
  }));
}

// Opens the board, does the work and starts the board again.
async function withBoard(port, work, forReading = false) {
  const transport = new Port(port);
  let loader;
  try {
    say("Connecting to the board...");
    progress(null);
    // Over USB the speed setting does nothing (a real copy took as long at 115200), but changing it later reopens the
    // port, and that can restart the board. So it's the same from the start.
    loader = new Loader({ transport, baudrate: SPEED, romBaudrate: SPEED, serialOptions: { bufferSize: 262144 }, terminal: { clean() {}, writeLine() {}, write() {} } });
    loader.forReading = forReading;
    try {
      await loader.main();
    } catch (error) {
      console.error(error);
      throw new Stop("The board didn't answer. Unplug it, hold the right button, plug it in and let go. Then try again. Nothing was changed.", { cause: error });
    }
    if (loader.chip.CHIP_NAME !== "ESP32-S3" || (await loader.detectFlashSize()) !== "16MB")
      throw new Stop("This doesn't look like one of the two boards. Nothing was changed.");
    await work(loader);
  } finally {
    try { // start the board again, also when something went wrong
      if (loader?.chip) await loader.startNormally().catch(() => {});
      await transport.setDTR(false);
      await transport.setRTS(true);
      await new Promise((done) => setTimeout(done, 200));
      await transport.setRTS(false);
    } catch (error) {
      console.warn(error); // unplugging it does the same
    }
    await transport.disconnect().catch(() => {});
  }
}

// The whole chip, in small pieces that are each checked. When the connection drops it connects again and goes on
// from the last good piece; it gives up after five drops without getting any further.
async function read(port) {
  const copy = new Uint8Array(FLASH).fill(0xff), size = 0x10000;
  const empty = md5(copy.subarray(0, size));
  const numbers = (...list) => new Uint8Array(new Uint32Array(list).buffer);
  let at = 0, drops = 0;
  while (at < FLASH)
    try {
      await withBoard(port, async (loader) => {
        say("Saving a copy of the board. Keep it plugged in and keep this page open...");
        while (at < FLASH) {
          // The board works out this sum much faster than it can send the piece, and empty pieces needn't be sent.
          if ((await loader.flashMd5sum(at, size)) === empty) {
            copy.fill(0xff, at, at + size); // a broken-off try can have left something here
            at += size;
            drops = 0;
            progress(at / FLASH);
            continue;
          }
          // About 12 KB a second on a real board: the helper program waits for the computer after every 63 bytes.
          // Not the library's readFlash: it lets the board send megabytes ahead, more than a browser keeps up with. Here
          // it sends 64 KB at most, with the same settings as install.sh's tool.
          await loader.checkCommand("read flash", loader.ESP_READ_FLASH, numbers(at, size, 0x1000, 64));
          for (let done = 0; done < size; ) {
            const block = await loader.transport.read(5000);
            if (!block.length || done + block.length > size) throw new ESPError("A piece came in wrong");
            copy.set(block, at + done);
            done += block.length;
            await loader.transport.write(numbers(done));
          }
          if (loader.toHex(await loader.transport.read(5000)) !== md5(copy.subarray(at, at + size))) throw new ESPError("A piece came in wrong");
          at += size;
          drops = 0;
          progress(at / FLASH);
        }
      }, true);
    } catch (error) {
      if (error instanceof Stop && !error.cause) throw error;
      console.warn(error);
      if (at < FLASH && ++drops === 5)
        throw new Stop("The copy couldn't be finished, so nothing was changed. Try another cable or USB port, or install without a copy.",
          { cause: new Error(`${(error.cause ?? error).message}, at ${Math.floor((at / FLASH) * 100)}%`) });
      await new Promise((done) => setTimeout(done, 1500));
      port = await samePort(port);
    }
  return { copy, port };
}

// After a restart the browser can see the board as a new one. Only taken when there is no doubt which it is.
async function samePort(port) {
  const ports = (await navigator.serial.getPorts()).filter((p) => p.getInfo().usbVendorId === 0x303a);
  return ports.includes(port) || ports.length !== 1 ? port : ports[0];
}

// Written in pieces, each checked on the board afterwards.
async function write(loader, parts) {
  const all = parts.reduce((sum, part) => sum + part.data.length, 0);
  let before = 0;
  for (const part of parts)
    for (let at = 0; at < part.data.length; at += PIECE) {
      const data = part.data.slice(at, at + PIECE);
      await loader.writeFlash({
        fileArray: [{ address: part.address + at, data }],
        flashMode: "keep", flashFreq: "keep", flashSize: "keep",
        eraseAll: false, compress: true, calculateMD5Hash: md5,
        reportProgress: (_, sent, total) => progress((before + (data.length * sent) / total) / all),
      });
      before += data.length;
    }
}

function save(copy, name) {
  const link = document.createElement("a");
  link.href = URL.createObjectURL(new Blob([copy]));
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 60000);
}

async function run(task) {
  let port;
  try {
    port = await navigator.serial.requestPort({ filters: [{ usbVendorId: 0x303a }] });
  } catch {
    return; // closed the list
  }
  let writing = false;
  busy = true;
  refresh();
  try {
    await task(port, () => (writing = true));
  } catch (error) {
    console.error(error);
    progress(0);
    say(error instanceof Stop ? error.message : writing
      ? "Installing stopped before it was done. Plug the board in again and start over. If it isn't found, hold the right button while you plug it in."
      : "The connection to the board was lost. Nothing was changed. Plug it in again and start over.", "bad");
    const cause = error.cause ?? (error instanceof Stop ? null : error);
    if (cause) $("percent").textContent = `Details: ${cause.message}`;
  }
  busy = false;
  refresh();
}

$("install").onclick = () => run(async (port, writing) => {
  say("Downloading Tomomix...");
  progress(null);
  const parts = await download(board());
  if ($("copy").checked) {
    const saved = await read(port);
    port = saved.port;
    save(saved.copy, `board copy ${board() === "lcd154" ? "1.54" : "2.16"} ${new Date().toISOString().slice(0, 10)}.bin`);
  }
  await withBoard(port, async (loader) => {
    writing();
    say("Installing Tomomix. Keep the board plugged in and keep this page open...");
    await write(loader, parts);
  });
  progress(1);
  say("Done! Tomomix is starting on your board. If it stays dark, unplug it and plug it in again.", "good");
});

// The browser only shows its list of boards right after a click, so choosing the file and starting are two steps.
let chosen = null;
$("choose").onclick = () => $("file").click();
$("file").onchange = () => {
  const file = $("file").files[0];
  $("file").value = "";
  if (!file) return;
  chosen = file.size === FLASH ? file : null;
  $("chosen").hidden = false;
  $("restore").hidden = !chosen;
  $("chosen").firstElementChild.textContent = chosen ? file.name : "That file isn't a full copy of a board.";
};
$("restore").onclick = () => run(async (port, writing) => {
  $("work").hidden = false;
  $("work").scrollIntoView({ block: "center" });
  const data = new Uint8Array(await chosen.arrayBuffer());
  await withBoard(port, async (loader) => {
    writing();
    say("Putting your copy back. Keep the board plugged in and keep this page open...");
    await write(loader, [{ address: 0, data }]);
  });
  progress(1);
  say("Done! The board is as it was when you saved that copy.", "good");
});

addEventListener("beforeunload", (event) => busy && event.preventDefault());
for (const input of document.querySelectorAll("[name=board]")) input.onchange = refresh;
$("unsupported").hidden = !!navigator.serial;
refresh();
