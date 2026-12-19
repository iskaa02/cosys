import { showHUD } from "@raycast/api";
import { requireConnected, runCommand } from "./cosys";

export default async function Command() {
  const s = await requireConnected();
  if (!s) return;
  await runCommand("hotspot");
  await showHUD(`Connecting through ${s!.name}…`);
}
