package com.example.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.example.demo.model.AppUser;
import com.example.demo.repo.appUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class ApiSecurityIntegrationTests {

    private static final String PASSWORD = "clave-local-segura-123";
    private static final String PRODUCTO = """
            {"nombre":"Proteína de fresa","descripcion":"2.2 kg","lote":"123456",
             "precioUnitario":1500.5,"fechaCaducidad":"2027-05-04"}
            """;

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    appUserRepo users;

    private String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private void register(String username) throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated());
    }

    private String login(String username) throws Exception {
        String body = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("accessToken").asText();
    }

    private String userToken() throws Exception {
        String username = unique("user");
        register(username);
        return login(username);
    }

    private String adminToken() throws Exception {
        String username = unique("admin");
        register(username);
        AppUser account = users.findByUsername(username).orElseThrow();
        account.setRole("ADMIN");
        users.save(account);
        return login(username);
    }

    private String createProducto(String adminToken) throws Exception {
        String body = mvc.perform(post("/producto").header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(PRODUCTO))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", startsWith("/producto/")))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    @Test
    void todosLosGetSonPublicos() throws Exception {
        String productId = createProducto(adminToken());
        String[] colecciones = {"/productos", "/comentarios", "/categorias", "/imagenes",
                "/comentarios/" + productId, "/categoria/producto/" + productId,
                "/imagenes/producto/" + productId, "/producto/" + productId};
        for (String url : colecciones) {
            mvc.perform(get(url)).andExpect(status().isOk());
        }
        String[] inexistentes = {"/producto/no-existe", "/comentario/no-existe",
                "/categoria/no-existe", "/imagen/no-existe"};
        for (String url : inexistentes) {
            mvc.perform(get(url)).andExpect(status().isNotFound());
        }
    }

    @Test
    void escrituraSinTokenResponde401() throws Exception {
        mvc.perform(post("/producto").contentType(MediaType.APPLICATION_JSON).content(PRODUCTO))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void userNoPuedeEscribirProductosNiCategorias() throws Exception {
        String token = userToken();
        mvc.perform(post("/producto").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(PRODUCTO))
                .andExpect(status().isForbidden());
        mvc.perform(post("/categoria").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nombre\":\"Suplementos\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void userYAdminPuedenEscribirComentariosEImagenes() throws Exception {
        String productId = createProducto(adminToken());
        for (String token : new String[] {userToken(), adminToken()}) {
            mvc.perform(post("/comentario/" + productId).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"username\":\"ana\",\"comentario_corto\":\"Bueno\",\"estrellas\":5}"))
                    .andExpect(status().isCreated());
            mvc.perform(post("/imagen/" + productId).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"url\":\"https://example.com/a.png\",\"prioridad\":1,\"tamanio\":\"md\",\"responsiva\":true}"))
                    .andExpect(status().isCreated());
        }
    }

    @Test
    void registroSiempreCreaRolUser() throws Exception {
        String username = unique("intruso");
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER"));
        assertThat(users.findByUsername(username).orElseThrow().getRole()).isEqualTo("USER");
    }

    @Test
    void loginEmiteJwtYCredencialesInvalidasResponden401() throws Exception {
        String token = userToken();
        assertThat(token.split("\\.")).hasSize(3);
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"no-existe\",\"password\":\"incorrecta-123\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void dtoInvalidoResponde400() throws Exception {
        mvc.perform(post("/producto").header("Authorization", "Bearer " + adminToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"nombre\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchModificaSoloLosCamposEnviados() throws Exception {
        String token = adminToken();
        String productId = createProducto(token);
        mvc.perform(patch("/producto/" + productId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nombre\":\"Nuevo nombre\"}"))
                .andExpect(status().isOk());
        String body = mvc.perform(get("/producto/" + productId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode producto = json.readTree(body);
        assertThat(producto.get("nombre").asText()).isEqualTo("Nuevo nombre");
        assertThat(producto.get("descripcion").asText()).isEqualTo("2.2 kg");
        assertThat(producto.get("lote").asText()).isEqualTo("123456");
    }

    @Test
    void openApiPublicaElEsquemaBearerJwt() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"))
                .andExpect(content -> assertThat(content.getResponse().getContentAsString())
                        .contains("/auth/login"));
    }
}
