// Tells the owner there is something to review: one email per reported
// player with open reports, naming nobody. What didn't go out is tried
// again at the next report and once a day. Without a key the report still
// waits on the review page.
export async function mailReports(env) {
  if (!env.RESEND_KEY || !env.REPORT_EMAIL) return;
  const db = env.FRIENDS;
  const waiting = await db.prepare(
    `SELECT reported, COUNT(*) AS n, SUM(mailed) AS mailed FROM reports WHERE closed IS NULL GROUP BY reported HAVING SUM(mailed) = 0 LIMIT 20`).all();
  for (const { reported } of waiting.results) {
    // Claimed first, so two reports at once don't send two emails.
    const mine = await db.prepare(
      "UPDATE reports SET mailed = 1 WHERE reported = ?1 AND closed IS NULL AND NOT EXISTS (SELECT 1 FROM reports WHERE reported = ?1 AND closed IS NULL AND mailed = 1)").bind(reported).run();
    if (!mine.meta.changes) continue;
    const sent = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: { Authorization: `Bearer ${env.RESEND_KEY}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        from: "Tomomix Friends <onboarding@resend.dev>", to: [env.REPORT_EMAIL], subject: "Tomomix: a player was reported",
        text: `There is a new report to review:\n${env.REVIEW_URL}\n`,
      }),
    }).then((r) => r.ok, () => false);
    if (!sent) {
      console.error("report email failed");
      await db.prepare("UPDATE reports SET mailed = 0 WHERE reported = ? AND closed IS NULL").bind(reported).run();
    }
  }
}
