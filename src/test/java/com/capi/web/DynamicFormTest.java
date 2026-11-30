package com.capi.web;

import com.capi.mock.MockServer;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DynamicFormTest {
    private static Playwright playwright;
    private static Browser browser;
    private static Thread serverThread;
    private Page page;

    @BeforeAll
    static void start() throws Exception {
        serverThread = new Thread(() -> {
            try {
                new MockServer().start();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        serverThread.start();
        Thread.sleep(300);
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @BeforeEach
    void openForm() {
        page = browser.newPage();
        page.navigate("http://127.0.0.1:" + MockServer.PORT + "/form");
    }

    @AfterAll
    static void stop() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @Test
    void showsHobbyAndClearsStaleValue() {
        var wrapper = page.getByTestId("q-hobby-details");
        var input = page.getByTestId("hobby-input");
        assertThat(wrapper).isHidden();
        page.getByLabel("Yes").check();
        assertThat(wrapper).isVisible();
        input.fill("Gardening");
        assertEquals("Gardening", input.inputValue());
        page.getByLabel("No").check();
        assertThat(wrapper).isHidden();
        page.getByLabel("Yes").check();
        assertEquals("", input.inputValue());
    }

    @Test
    void rendersRosterWithIndependentSkipLogic() {
        var addMember = page.getByTestId("add-member-btn");
        addMember.click();
        addMember.click();
        assertThat(page.getByTestId("roster-member-1")).isVisible();
        assertThat(page.getByTestId("roster-member-2")).isVisible();
        page.getByTestId("member-name-1").fill("Ramesh");
        page.getByTestId("member-age-1").fill("32");
        assertThat(page.getByTestId("member-job-wrapper-1")).isVisible();
        page.getByTestId("member-job-1").fill("Farmer");
        page.getByTestId("member-name-2").fill("Asha");
        page.getByTestId("member-age-2").fill("10");
        assertThat(page.getByTestId("member-job-wrapper-2")).isHidden();

        page.getByLabel("No").check();
        page.getByTestId("submit-btn").click();
        String output = page.getByTestId("submission-output").textContent();
        assertEquals(true, output.contains("\"has_hobby\":\"No\""));
        assertEquals(true, output.contains("\"hobby_name\":\"\""));
        assertEquals(true, output.contains("\"member_job_1\":\"Farmer\""));
        assertEquals(true, output.contains("\"member_job_2\":\"\""));
    }
}
