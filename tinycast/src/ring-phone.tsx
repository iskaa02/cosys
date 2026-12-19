import { showHUD } from "@raycast/api";
import { requireConnected, runCommand } from "./cosys";

export default async function Command() {
  const s = await requireConnected();
  if (!s) return;
  await runCommand("ring");
  await showHUD(`Ringing ${s!.name}. Run again to stop.`);
}
