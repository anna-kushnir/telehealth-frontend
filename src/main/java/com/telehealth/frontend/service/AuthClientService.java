package com.telehealth.frontend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AuthClientService {

    private final RestTemplate restTemplate;
    private final DpopProofService dpopProofService;

    @Value("${gateway.url}")
    private String gatewayUrl;

    public void register(String email, String password, boolean enable2fa) {
        String url = gatewayUrl + "/api/v1/auth/register";
        Map<String, Object> request = new HashMap<>();
        request.put("email", email);
        request.put("password", password);
        request.put("role", "ROLE_PATIENT");
        request.put("enable2fa", enable2fa);

        restTemplate.postForEntity(url, request, Map.class);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> login(String email, String password) {
        String url = gatewayUrl + "/api/v1/auth/login";
        Map<String, String> request = new HashMap<>();
        request.put("email", email);
        request.put("password", password);

        ResponseEntity<Map> response = sendRequestWithDpopProof(url, request);
        Map<String, Object> body = response.getBody() != null ? new HashMap<>(response.getBody()) : new HashMap<>();

        if (response.getStatusCode() == HttpStatus.ACCEPTED) {
            body.put("requires2fa", true);
        }
        return body;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> verify2fa(String email, String code) {
        String url = gatewayUrl + "/api/v1/auth/verify-2fa";
        Map<String, String> request = new HashMap<>();
        request.put("email", email);
        request.put("code", code);

        ResponseEntity<Map> response = sendRequestWithDpopProof(url, request);
        return response.getBody();
    }

    private ResponseEntity<Map> sendRequestWithDpopProof(String url, Map<String, String> request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("DPoP", dpopProofService.createProof("POST", url, null));
        HttpEntity<Map<String, String>> entity = new HttpEntity<>(request, headers);

        return restTemplate.exchange(url, HttpMethod.POST, entity, Map.class);
    }
}
