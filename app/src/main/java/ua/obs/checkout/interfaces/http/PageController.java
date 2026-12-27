package ua.obs.checkout.interfaces.http;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ua.obs.checkout.application.WalletProperties;

/** The page itself is static: everything about the payment comes from the state request and is shown as text. */
@RestController
class PageController {
    private static final MediaType SCRIPT = new MediaType("text", "javascript", java.nio.charset.StandardCharsets.UTF_8), STYLE = new MediaType("text", "css", java.nio.charset.StandardCharsets.UTF_8),
            HTML = new MediaType("text", "html", java.nio.charset.StandardCharsets.UTF_8);
    private final byte[] pay = read("pay.html"), challenge = read("challenge.html"), method = read("method.html"), done = read("method-done.html"), back = read("return.html"), wallet = read("wallet.html"), walletScript = read("wallet.js"), script = read("page.js"), style = read("page.css");

    private final byte[] association;
    PageController(WalletProperties wallets) {
        try { association = wallets.apple().enabled() ? Files.readAllBytes(Path.of(wallets.apple().domainAssociation())) : null; } catch (IOException missing) { throw new UncheckedIOException(missing); }
    }

    @GetMapping("/pay/{token}") ResponseEntity<byte[]> pay(@PathVariable String token) { return answer(HTML, pay); }
    @GetMapping("/pay/{token}/challenge") ResponseEntity<byte[]> challenge(@PathVariable String token) { return answer(HTML, challenge); }
    @GetMapping("/pay/{token}/method") ResponseEntity<byte[]> method(@PathVariable String token) { return answer(HTML, method); }
    /** The issuer opens this inside its hidden frame when it has finished. */
    @RequestMapping(path = "/3ds/method", method = {RequestMethod.GET, RequestMethod.POST}) ResponseEntity<byte[]> done() { return answer(HTML, done); }
    /** The issuer's page sends the buyer here. What it posts is ignored: the result is asked from the 3-D Secure server. */
    @RequestMapping(path = "/3ds/return", method = {RequestMethod.GET, RequestMethod.POST}) ResponseEntity<byte[]> back() { return answer(HTML, back); }
    @GetMapping("/pay/{token}/wallet") ResponseEntity<byte[]> wallet(@PathVariable String token) { return answer(HTML, wallet); }
    @GetMapping("/assets/wallet.js") ResponseEntity<byte[]> walletScript() { return answer(SCRIPT, walletScript); }
    /** Apple reads this file to check that the domain belongs to the merchant. */
    @GetMapping("/.well-known/apple-developer-merchantid-domain-association") ResponseEntity<byte[]> domain() { return association == null ? ResponseEntity.notFound().build() : answer(MediaType.TEXT_PLAIN, association); }
    @GetMapping("/assets/page.js") ResponseEntity<byte[]> script() { return answer(SCRIPT, script); }
    @GetMapping("/assets/page.css") ResponseEntity<byte[]> style() { return answer(STYLE, style); }

    private static ResponseEntity<byte[]> answer(MediaType type, byte[] body) { return ResponseEntity.ok().contentType(type).body(body); }
    private static byte[] read(String name) { try { return new ClassPathResource("page/" + name).getContentAsByteArray(); } catch (IOException missing) { throw new UncheckedIOException(missing); } }
}
