import { showHUD } from "@raycast/api";
import { execFile } from "node:child_process";
import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

/** What the Cosys app writes to ~/Library/Application Support/Cosys/status.json. */
export interface Snapshot {
  paired: boolean;
  connected: boolean;
  name: string;
  model: string;
  battery: number;
  charging: boolean;
  net: "wifi" | "cellular" | "none";
  signal: number;
  carrier: string;
  hotspot: string;
  transport?: string;
  macOnHotspot: boolean;
  updated: string;
}

export const STATUS_PATH = join(homedir(), "Library/Application Support/Cosys/status.json");

export function readSnapshot(): Snapshot | null {
  try {
    return JSON.parse(readFileSync(STATUS_PATH, "utf8")) as Snapshot;
  } catch {
    return null;
  }
}

/** Runs a cosys:// command in the background, without bringing anything to the front. */
export function runCommand(command: string): Promise<void> {
  return new Promise((resolve) => execFile("/usr/bin/open", ["-g", "cosys://" + command], () => resolve()));
}


/** Shows a HUD and returns null when the phone can't take a command right now. */
export async function requireConnected(): Promise<Snapshot | null> {
  const s = readSnapshot();
  if (!s) {
    await showHUD("Cosys isn't running");
    return null;
  }
  if (!s.paired) {
    await showHUD("Pair your phone in Cosys first");
    return null;
  }
  if (!s.connected) {
    await showHUD(`${s.name} isn't connected`);
    return null;
  }
  return s;
}

export function networkLabel(s: Snapshot): string {
  if (s.net === "wifi") return "Wi-Fi";
  if (s.net === "cellular") return s.carrier || "Mobile data";
  return "No network";
}

export function hotspotLabel(s: Snapshot): string {
  return (
    { on: "On", enabling: "Turning on…", disabling: "Turning off…", failed: "Couldn't start" } as Record<string, string>
  )[s.hotspot] ?? "Off";
}
