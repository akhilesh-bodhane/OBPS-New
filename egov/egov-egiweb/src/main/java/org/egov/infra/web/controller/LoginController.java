/*
 *    eGov  SmartCity eGovernance suite aims to improve the internal efficiency,transparency,
 *    accountability and the service delivery of the government  organizations.
 *
 *     Copyright (C) 2017  eGovernments Foundation
 *
 *     The updated version of eGov suite of products as by eGovernments Foundation
 *     is available at http://www.egovernments.org
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program. If not, see http://www.gnu.org/licenses/ or
 *     http://www.gnu.org/licenses/gpl.html .
 *
 *     In addition to the terms of the GPL license to be adhered to in using this
 *     program, the following additional terms are to be complied with:
 *
 *         1) All versions of this program, verbatim or modified must carry this
 *            Legal Notice.
 *            Further, all user interfaces, including but not limited to citizen facing interfaces,
 *            Urban Local Bodies interfaces, dashboards, mobile applications, of the program and any
 *            derived works should carry eGovernments Foundation logo on the top right corner.
 *
 *            For the logo, please refer http://egovernments.org/html/logo/egov_logo.png.
 *            For any further queries on attribution, including queries on brand guidelines,
 *            please contact contact@egovernments.org
 *
 *         2) Any misrepresentation of the origin of the material is prohibited. It
 *            is required that all modified versions of this material be marked in
 *            reasonable ways as different from the original version.
 *
 *         3) This license does not grant any rights to any user of the program
 *            with regards to rights under trademark law for use of the trade names
 *            or trademarks of eGovernments Foundation.
 *
 *   In case of any queries, you can reach eGovernments Foundation at contact@egovernments.org.
 *
 */

package org.egov.infra.web.controller;

import org.egov.infra.admin.common.service.IdentityRecoveryService;
import org.egov.infra.admin.master.entity.Location;
import org.egov.infra.admin.master.service.LocationService;
import org.egov.infra.validation.ValidatorUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import org.egov.infra.security.token.service.OtpThrottleService;
import org.egov.infra.security.util.RequestIdentityResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.List;

@Controller
@RequestMapping(value = "/login")
public class LoginController {

    private static final String RESET_TOKEN_SESSION_ATTR = "pwd_reset_token";

    @Autowired
    private IdentityRecoveryService identityRecoveryService;

    @Autowired
    private LocationService locationService;

    @Autowired
    private ValidatorUtils validatorUtils;

    @Autowired
    private OtpThrottleService otpThrottleService;

    private final RequestIdentityResolver requestIdentityResolver = new RequestIdentityResolver();

    @Value("${user.pwd.strength}")
    private String passwordStrength;

    @PostMapping("password/recover")
    public String sendPasswordRecoveryURL(@RequestParam String identity,
                                          @RequestParam String originURL,
                                          @RequestParam boolean byOTP,
                                          final RedirectAttributes redirectAttrib) {
        redirectAttrib.addFlashAttribute("recovered", identityRecoveryService.generateAndSendUserPasswordRecovery(identity,
                originURL + "/egi/login/password/reset?token=", byOTP));
        redirectAttrib.addFlashAttribute("byOTP", byOTP);
        return "redirect:/login/secure";
    }

    @GetMapping(value = "password/reset", params = "token")
    public String captureResetToken(@RequestParam final String token, HttpSession session) {
        session.setAttribute(RESET_TOKEN_SESSION_ATTR, token);
        return "redirect:/login/password/reset";
    }

    @PostMapping("password/reset/otp")
    @ResponseBody
    public void captureResetTokenFromOtp(@RequestParam final String token, HttpSession session) {
        session.setAttribute(RESET_TOKEN_SESSION_ATTR, token);
    }

    @GetMapping("password/reset")
    public String viewPasswordReset(HttpSession session, Model model, HttpServletRequest request) {
        String token = (String) session.getAttribute(RESET_TOKEN_SESSION_ATTR);
        String throttleKey = resetThrottleKey(request);
        boolean valid = false;
        if (token != null && !otpThrottleService.isLocked(throttleKey)) {
            valid = identityRecoveryService.tokenValid(token);
            if (!valid) {
                // a wrong or expired token is dropped so that every guess has to be submitted (and counted) again
                session.removeAttribute(RESET_TOKEN_SESSION_ATTR);
                otpThrottleService.recordFailure(throttleKey);
            }
        }
        model.addAttribute("valid", valid);
        return "password/reset";
    }

    @PostMapping(value = "password/reset")
    public String validateAndSendNewPassword(HttpSession session, @RequestParam final String newPassword,
                                             @RequestParam final String confirmPwd, final RedirectAttributes redirectAttrib,
                                             HttpServletRequest request) {
        String token = (String) session.getAttribute(RESET_TOKEN_SESSION_ATTR);
        if (token == null) {
            return "redirect:/login/password/reset";
        }
        String throttleKey = resetThrottleKey(request);
        if (otpThrottleService.isLocked(throttleKey)) {
            session.removeAttribute(RESET_TOKEN_SESSION_ATTR);
            return "redirect:/login/password/reset";
        }

        if (!newPassword.equals(confirmPwd)) {
            redirectAttrib.addFlashAttribute("error", "err.login.pwd.mismatch");
            return "redirect:/login/password/reset";
        }

        if (!validatorUtils.isValidPassword(newPassword)) {
            redirectAttrib.addFlashAttribute("error", "usr.pwd.strength.msg." + passwordStrength);
            return "redirect:/login/password/reset";
        }

        session.removeAttribute(RESET_TOKEN_SESSION_ATTR);
        boolean reset = identityRecoveryService.validateAndResetPassword(token, newPassword);
        if (!reset)
            otpThrottleService.recordFailure(throttleKey);
        redirectAttrib.addFlashAttribute("reset", reset);
        return "redirect:/login/secure";
    }

    // the recovery token is not tied to a user name, so attempts are counted per client address
    private String resetThrottleKey(HttpServletRequest request) {
        return "pwd-reset:" + requestIdentityResolver.resolveClientIp(request);
    }

    @PostMapping("requiredlocations")
    @ResponseBody
    public List<Location> requiredLocations(@RequestParam final String username) {
        return locationService.getLocationRequiredByUserName(username);
    }
}
