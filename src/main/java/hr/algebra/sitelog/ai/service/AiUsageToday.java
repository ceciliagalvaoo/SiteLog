package hr.algebra.sitelog.ai.service;

/** AI requests of the signed-in user today, for "x of 20 left" on the shift note screen. */
public record AiUsageToday(int used, int limit) {

	public int remaining() {
		return Math.max(0, limit - used);
	}

	public boolean exhausted() {
		return remaining() == 0;
	}

}
