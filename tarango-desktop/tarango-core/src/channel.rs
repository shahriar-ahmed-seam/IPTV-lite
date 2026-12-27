use serde::{Deserialize, Serialize};
use crate::guide;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Channel {
    pub name: String,
    pub url: String,
    pub group: String,
    pub logo: Option<String>,
    pub country: String,
    pub region: String,
    pub title: String,
    pub key: String,
    pub topic: String,
    pub global_topics: Vec<String>,
    pub search: String,
    pub bangla: bool,
    #[serde(default)]
    pub user_agent: Option<String>,
    #[serde(default)]
    pub referer: Option<String>,
}

impl Channel {
    pub fn new(
        name: impl Into<String>,
        url: impl Into<String>,
        group: impl Into<String>,
        logo: Option<String>,
    ) -> Self {
        Self::new_with_country(name, url, group, logo, "")
    }

    pub fn new_with_country(
        name: impl Into<String>,
        url: impl Into<String>,
        group: impl Into<String>,
        logo: Option<String>,
        country: impl Into<String>,
    ) -> Self {
        Self::new_full(name, url, group, logo, country, None, None)
    }

    pub fn new_full(
        name: impl Into<String>,
        url: impl Into<String>,
        group: impl Into<String>,
        logo: Option<String>,
        country: impl Into<String>,
        user_agent: Option<String>,
        referer: Option<String>,
    ) -> Self {
        let name = name.into();
        let url = url.into();
        let group_raw = group.into();
        let group = if group_raw.is_empty() {
            "Other".to_string()
        } else {
            group_raw
        };
        let logo = logo.and_then(|l| if l.is_empty() { None } else { Some(l) });
        let user_agent = user_agent
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty());
        let referer = referer
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty());
        let mut country = country.into().trim().to_uppercase();
        if country == "GB" {
            country = "UK".to_string();
        }
        let region = guide::region_for_country(&country).to_string();
        let title = guide::title(&name);
        let key = title.to_lowercase();

        let mut search = format!("{} {}", guide::search_key(&name), guide::search_key(&title));
        if !country.is_empty() {
            let (_flag, en, bn) = guide::country_meta(&country);
            search.push(' ');
            search.push_str(&country.to_lowercase());
            if !en.is_empty() {
                search.push(' ');
                search.push_str(&guide::search_key(en));
            }
            if !bn.is_empty() {
                search.push(' ');
                search.push_str(&guide::search_key(bn));
            }
        }

        let bangla = guide::is_bangla(&name, &group, &title);
        let topic = guide::topic(&name, &group).to_string();
        let global_topics = guide::global_topics(&name, &group)
            .into_iter()
            .map(String::from)
            .collect();

        Self {
            name,
            url,
            group,
            logo,
            country,
            region,
            title,
            key,
            topic,
            global_topics,
            search,
            bangla,
            user_agent,
            referer,
        }
    }

    pub fn matches(&self, tab: &str) -> bool {
        guide::matches_tab(self, tab)
    }

    pub fn matches_for_mode(&self, tab: &str, is_global: bool) -> bool {
        if is_global {
            guide::matches_global_tab(self, tab)
        } else {
            guide::matches_tab(self, tab)
        }
    }

    /// Merge fresher metadata (better logo/group/name/country/headers) for the same URL.
    pub fn merge_metadata(&self, fresher: &Channel) -> Option<Channel> {
        if self.url != fresher.url {
            return None;
        }
        let next_name = if !fresher.name.is_empty() {
            fresher.name.as_str()
        } else {
            self.name.as_str()
        };
        let next_group = if !fresher.group.is_empty()
            && fresher.group != "Other"
            && fresher.group != "Favorites"
        {
            fresher.group.as_str()
        } else {
            self.group.as_str()
        };
        let next_logo = fresher.logo.as_ref().or(self.logo.as_ref()).cloned();
        let next_country = if !fresher.country.is_empty() {
            fresher.country.as_str()
        } else {
            self.country.as_str()
        };
        let next_ua = fresher.user_agent.as_ref().or(self.user_agent.as_ref()).cloned();
        let next_ref = fresher.referer.as_ref().or(self.referer.as_ref()).cloned();

        if next_name == self.name
            && next_group == self.group
            && next_logo == self.logo
            && next_country == self.country
            && next_ua == self.user_agent
            && next_ref == self.referer
        {
            None
        } else {
            Some(Channel::new_full(
                next_name,
                self.url.clone(),
                next_group,
                next_logo,
                next_country,
                next_ua,
                next_ref,
            ))
        }
    }
}
