package dev.ltp.control.target;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The DNS method of US-21: a TXT record at {@code _ltp-challenge.<host>} with the value
 * {@code ltp-verify=<token>}. Other TXT records at that name are allowed (for example the token of an
 * earlier target of the same host).
 */
@Component
class DnsTxtCheck {

    private final TxtResolver resolver;

    DnsTxtCheck(TxtResolver resolver) {
        this.resolver = resolver;
    }

    CheckResult check(String host, String token) {
        String name = TargetToken.dnsName(host);
        List<String> values;
        try {
            values = resolver.txt(name);
        } catch (TxtResolver.LookupFailed e) {
            return CheckResult.notFound("DNS: lookup of " + name + " failed (" + e.getMessage() + ")");
        }
        if (values.isEmpty()) {
            return CheckResult.notFound("DNS: no TXT record at " + name);
        }
        String expected = TargetToken.txtValue(token);
        if (values.stream().map(String::strip).anyMatch(expected::equals)) {
            return CheckResult.found(VerificationMethod.DNS);
        }
        return CheckResult.notFound("DNS: " + values.size() + (values.size() == 1 ? " TXT record" : " TXT records")
                + " at " + name + ", none is " + TargetToken.TXT_PREFIX + "<this target's token>");
    }
}
