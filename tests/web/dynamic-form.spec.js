const { test, expect } = require('@playwright/test');

test.describe('Scenario B: Dynamic Form Rendering & Skip Logic', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/form');
  });

  test('shows "What is your hobby?" when "Yes" is selected, and hides/clears it when switched to "No"', async ({
    page,
  }) => {
    const hobbyDetailsWrapper = page.getByTestId('q-hobby-details');
    const hobbyInput = page.getByTestId('hobby-input');

    // Initial state: dependent question must be hidden
    await expect(hobbyDetailsWrapper).toBeHidden();

    // Select "Yes" -> dependent text input becomes visible
    await page.getByLabel('Yes').check();
    await expect(hobbyDetailsWrapper).toBeVisible();
    await expect(hobbyInput).toBeVisible();

    // Enter a value
    await hobbyInput.fill('Gardening');
    await expect(hobbyInput).toHaveValue('Gardening');

    // Change answer to "No" -> field hides AND stale value is cleared
    await page.getByLabel('No').check();
    await expect(hobbyDetailsWrapper).toBeHidden();

    // Re-select "Yes" -> confirm no stale answer leaked back into payload
    await page.getByLabel('Yes').check();
    await expect(hobbyInput).toHaveValue('');
  });

  test('renders dynamic repeating household roster with independent nested skip logic', async ({
    page,
  }) => {
    const addMemberBtn = page.getByTestId('add-member-btn');

    // Add 2 household members dynamically
    await addMemberBtn.click();
    await addMemberBtn.click();

    await expect(page.getByTestId('roster-member-1')).toBeVisible();
    await expect(page.getByTestId('roster-member-2')).toBeVisible();

    // Member 1 is an adult (age 32) -> Occupation field should appear
    await page.getByTestId('member-name-1').fill('Ramesh');
    await page.getByTestId('member-age-1').fill('32');
    await expect(page.getByTestId('member-job-wrapper-1')).toBeVisible();
    await page.getByTestId('member-job-1').fill('Farmer');

    // Member 2 is a child (age 10) -> Occupation field must stay hidden
    await page.getByTestId('member-name-2').fill('Asha');
    await page.getByTestId('member-age-2').fill('10');
    await expect(page.getByTestId('member-job-wrapper-2')).toBeHidden();

    // Submit and verify clean JSON payload
    await page.getByLabel('No').check();
    await page.getByTestId('submit-btn').click();

    const outputText = await page.getByTestId('submission-output').textContent();
    const submitted = JSON.parse(outputText);
    expect(submitted.has_hobby).toBe('No');
    expect(submitted.hobby_name).toBe('');
    expect(submitted.member_job_1).toBe('Farmer');
    expect(submitted.member_job_2).toBe('');
  });
});