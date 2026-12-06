package in.sanghi.ride;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class IncomingSmsTest {
  @Test public void masksOtpIdentityNumberEmailAndLinkBeforeReview() {
    assertEquals("PAN [ID], OTP [number]. Email [address] or open [link]",
        IncomingSms.mask("PAN ABCDE1234F, OTP १२३४. Email user@example.com or open https://example.invalid/1234"));
  }
}
